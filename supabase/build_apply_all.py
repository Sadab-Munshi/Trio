#!/usr/bin/env python3
"""Generate or verify apply_all.sql from the numbered migration files."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path


SUPABASE_DIR = Path(__file__).resolve().parent
REPO_ROOT = SUPABASE_DIR.parent
MIGRATIONS_DIR = SUPABASE_DIR / "migrations"
OUTPUT = SUPABASE_DIR / "apply_all.sql"
SEPARATOR = "-- " + "=" * 76 + "\n"
HEADER = (
    "-- Trio Supabase schema: all numbered migrations concatenated in order.\n"
    "-- Paste this complete file once into the Supabase SQL Editor.\n"
    "-- Generated from supabase/migrations/*.sql; do not edit out of sync.\n"
)


def render() -> str:
    migrations = sorted(MIGRATIONS_DIR.glob("*.sql"))
    if not migrations:
        raise ValueError(f"No migration files found in {MIGRATIONS_DIR}")

    parts = [HEADER]
    for migration in migrations:
        relative_path = migration.relative_to(REPO_ROOT).as_posix()
        parts.append("\n" + SEPARATOR)
        parts.append(f"-- BEGIN {relative_path}\n")
        parts.append(SEPARATOR + "\n")
        parts.append(migration.read_text(encoding="utf-8").rstrip() + "\n")
        parts.append("\n" + SEPARATOR)
        parts.append(f"-- END {relative_path}\n")
        parts.append(SEPARATOR)
    return "".join(parts)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--check",
        action="store_true",
        help="fail if apply_all.sql differs from the concatenated migrations",
    )
    args = parser.parse_args()

    expected = render()
    if args.check:
        try:
            actual = OUTPUT.read_text(encoding="utf-8")
        except FileNotFoundError:
            print(f"Missing generated file: {OUTPUT}", file=sys.stderr)
            return 1
        if actual != expected:
            print(
                "apply_all.sql is out of sync. Run: "
                "python3 supabase/build_apply_all.py",
                file=sys.stderr,
            )
            return 1
        print("apply_all.sql matches all numbered migrations.")
        return 0

    OUTPUT.write_text(expected, encoding="utf-8")
    print(f"Generated {OUTPUT.relative_to(REPO_ROOT)} from numbered migrations.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
