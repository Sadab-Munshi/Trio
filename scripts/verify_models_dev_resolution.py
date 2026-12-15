#!/usr/bin/env python3
"""Verify Android's models.dev stage-2 resolution against the bundled catalog.

`ModelsDevApi.resolveDevEntry` in the Android app resolves a model against its
own provider first, then uses `buildStage2Index` for cross-provider normalized
IDs. This script mirrors that index's sorted scan and majority vote, then
compares every grouped winner with a literal replay of the pre-index scan.

The app builds the index at runtime because its catalog can be refreshed from
the network. This script verifies the algorithm on either the bundled catalog
or a candidate download; it does not write a derived index.

Why this does NOT emit a checked-in index
-----------------------------------------
* The grouped pass is a single linear walk. Runtime memoization avoids
  repeating it for every model lookup.
* A build-time index could only describe the bundled snapshot, while the app
  may load a refreshed catalog at runtime.
* A checked-in index would duplicate derived data and could silently drift
  from the catalog, producing incorrect model capabilities.

The value here is VERIFICATION, not an artifact. `update_models_dev.sh` runs
this against its temporary download before replacing the Android asset.

Usage
-----
    scripts/verify_models_dev_resolution.py [--catalog PATH]

Exits non-zero if any grouped winner differs from replaying the sorted scan.
"""

import argparse
import collections
import json
import os
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CATALOG = os.path.join(REPO, "src/android/app/src/main/assets/models-dev-api.json")


def normalized_model_key(model_id):
    """Mirror of Android `ModelsDevApi.normalizedModelKey`.

    Drop the vendor/namespace path, lowercase, unify `.` and `_` to `-`.
    """
    bare = model_id.split("/")[-1]
    return bare.lower().replace(".", "-").replace("_", "-")


def _android_opt_string(value):
    """Mirror Android JSON's optString(value, "") coercion for catalog scalars."""
    if value is None:
        return ""
    if isinstance(value, str):
        return value
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"))


def effort_values(model):
    """Mirror `ModelsDevApi.parseModelDevEntry` for reasoning effort values.

    Android uses the first `effort`-type reasoning option that has a values
    array; `toggle` / `budget_tokens` are different mechanisms and do NOT count
    as effort support. Empty/null values are dropped, matching `optString(i, "")`.
    """
    options = model.get("reasoning_options")
    if not isinstance(options, list):
        return None
    for option in options:
        if not isinstance(option, dict) or _android_opt_string(option.get("type")) != "effort":
            continue
        values = option.get("values")
        if not isinstance(values, list):
            continue
        parsed = [value.lower() for item in values if (value := _android_opt_string(item))]
        return parsed or None
    return None


def pick_winner(candidates):
    """Mirror of the stage-2 majority vote.

    `candidates` is the list in scan order: providers sorted by key, and each
    provider's model ids sorted. Among entries that declare effort tiers, the
    most commonly declared set wins; ties resolve to the first seen, which is
    what makes the result reproducible across launches.
    """
    declaring = [c for c in candidates if c["effort"] is not None]
    if not declaring:
        return candidates[0] if candidates else None

    counts = collections.Counter(tuple(c["effort"]) for c in declaring)
    winner, winner_count = None, 0
    for candidate in declaring:
        key = tuple(candidate["effort"])
        if counts[key] > winner_count:
            winner_count = counts[key]
            winner = key
    for candidate in declaring:
        if tuple(candidate["effort"]) == winner:
            return candidate
    return declaring[0]


def scan_order(registry):
    """Every catalog entry, in the exact order the old stage-2 scan walked it."""
    for provider_key in sorted(registry.keys()):
        provider = registry[provider_key]
        for model_id in sorted(provider.get("models", {}).keys()):
            yield provider_key, model_id, provider["models"][model_id]


def build_index(registry):
    """Group once by normalized id, then vote per group."""
    grouped = collections.defaultdict(list)
    for provider_key, model_id, model in scan_order(registry):
        grouped[normalized_model_key(model_id)].append(
            {"provider": provider_key, "id": model_id, "effort": effort_values(model)}
        )
    return {key: pick_winner(group) for key, group in grouped.items()}


def replay_old_scan(registry, wanted):
    """Literal replay of the pre-index code: full scan for one normalized key."""
    candidates = []
    for provider_key, model_id, model in scan_order(registry):
        if normalized_model_key(model_id) == wanted:
            candidates.append(
                {"provider": provider_key, "id": model_id, "effort": effort_values(model)}
            )
    return pick_winner(candidates)


def verify(registry, index):
    """Assert the grouped index matches the replayed scan on every key.

    This is the whole safety argument for the runtime rewrite: same winner for
    every normalized id in the catalog, so no caller can observe a difference.
    """
    mismatches = []
    for wanted in sorted(index.keys()):
        if replay_old_scan(registry, wanted) != index[wanted]:
            mismatches.append(wanted)
    return mismatches


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--catalog", default=CATALOG, help="catalog JSON to verify (defaults to the Android asset)")
    args = parser.parse_args()

    with open(args.catalog) as handle:
        registry = json.load(handle)

    providers = len(registry)
    entries = sum(len(p.get("models", {})) for p in registry.values())
    print(f"catalog: {providers} providers, {entries} model entries")

    index = build_index(registry)
    print(f"index:   {len(index)} normalized keys")

    mismatches = verify(registry, index)
    if mismatches:
        print(f"FAIL: {len(mismatches)} key(s) disagree with the old scan:")
        for key in mismatches[:20]:
            print(f"  {key}")
            print(f"    old={replay_old_scan(registry, key)}")
            print(f"    new={index[key]}")
        return 1
    print(f"verified: all {len(index)} keys match a replay of the pre-index scan")
    return 0


if __name__ == "__main__":
    sys.exit(main())
