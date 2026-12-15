# Trio

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-lightgrey.svg)](#building-from-source)

**Your private, on-device AI agent.**

Trio brings leading models — Claude, GPT, Gemini and more — into a native
mobile experience, and gives them a real computer to work with: a full Linux
shell running on your device, browser automation, extensible skills, persistent
memory, and deep system integration.

It is free, and fully open source.

**We believe that in the age of AI, technical design and code are no longer
where a product's advantage lies. The best agent emerges from a tight feedback
loop with the people who use it — their expectations and their reports are
what converge on the product.**

Official website: **[trio.app](https://trio.app)**

<a href="https://github.com/Sadab-Munshi/Trio/releases">
  <img alt="Get the APK on GitHub" height="48" src="assets/badge-android.svg" />
</a>

---

## What it does

| | |
|---|---|
| **Bring your own model** | Claude, GPT, Gemini and other providers, via your own API keys or account sign-in. |
| **A real Linux shell** | A sandboxed Alpine Linux environment runs on-device — the agent can install packages, run scripts, and work with real files. |
| **Device integration** | Calendar, contacts, photos, notifications, alarms, media, accessibility and more, exposed to the agent as tools. |
| **Browser automation** | The agent can browse and interact with the web on your behalf. |
| **Skills & memory** | Extensible skills plus persistent memory across sessions. |
| **Workspaces** | Organise work into separate contexts, addressable via `trio://workspace/`. |
| **Native offloads** | Heavy or platform-specific work is handed to native code instead of the sandbox. |

---

## What you can do with Trio

A few things people use it for:

- **Work with local files** — mount a folder, research its contents, and write
  Markdown notes back into it as a normal workspace.
- **Turn shared messages into tasks** — share a page or message into Trio and
  ask the agent to extract, organize, and follow up on the useful details.
- **Automate device workflows** — combine the Linux shell, Android integrations,
  and skills to handle repeatable tasks.

**External community resource: [OpenMinis/AwesomeMinis](https://github.com/OpenMinis/AwesomeMinis)** — a curated,
community-contributed collection of use cases and workflows across health,
productivity, research, finance and developer tooling.

---

## Skills

A **skill** is a folder with a `SKILL.md` file — instructions, and optionally scripts,
references and assets — that the agent loads on demand when a request matches it.
Metadata stays in context for triggering; the body and bundled resources load only
when the skill is actually used.

Trio has its own tool system, but it does not require skills written specifically
for it: **skills built for Claude, Codex, OpenClaw or Hermes Agent generally run in
Trio as-is.** Skills that have been adapted to Trio's tools simply run better —
they can reach the Linux shell, device integrations and native offloads directly.

**External skills catalog: [OpenMinis/MinisSkills](https://github.com/OpenMinis/MinisSkills)** — maintained by
OpenMinis as a separate community project, with skills adapted for Trio alongside
ones built for it from scratch, covering TTS, search, media downloads, health
analysis, cloud APIs and more.

---

## Building from source

Trio ships an on-device Linux sandbox. PRoot, Alpine, and the rclone Android
binding are built from source rather than committed as generated binaries.
This quick start covers Android. Some vendored sources are retained for
reference, but these commands initialize and build only Android dependencies.

**→ See [BUILDING.md](BUILDING.md) for the Android toolchain requirements and
first-build guide.**

The short version:

```sh
git clone https://github.com/Sadab-Munshi/Trio.git
cd Trio
git submodule update --init deps/proot
./deps/build_proot.sh
./scripts/prepare_android_sandbox.sh
./deps/build_rclone_android.sh
mkdir -p src/android/app/libs && cp deps/build/rclone/rclone.aar src/android/app/libs/
cd src/android && ./gradlew :app:assembleDebug
```

The guide also covers build-time customization and troubleshooting.

---

## Repository layout

```
src/android/      Android app (Kotlin / Compose) + JNI native code
src/shared/       Shared specifications, fixtures, and manual sources
deps/             Android dependency build scripts, submodules, and vendored sources
docs/specs/       Architecture and interface specifications
scripts/          Android build and developer tooling
```

---

## Acknowledgements

Trio stands on a great deal of open-source work. Our thanks to the
maintainers of these projects — the full inventory, with versions and license
terms, is in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

**The sandbox** — the heart of the product:

- **[PRoot](https://github.com/termux/proot)** (GPLv2) — user-space chroot for
  the Android sandbox, via [our fork](https://github.com/OpenMinis/proot);
  **[talloc](https://talloc.samba.org)** (LGPLv3+) underpins it.
- **[Alpine Linux](https://alpinelinux.org)** — the minirootfs the sandbox boots.

**Android** — [AndroidX & Jetpack Compose](https://developer.android.com/jetpack),
[OkHttp](https://square.github.io/okhttp/), [Coil](https://coil-kt.github.io/coil/),
[kotlinx](https://github.com/Kotlin) serialization & coroutines,
[multiplatform-markdown-renderer](https://github.com/mikepenz/multiplatform-markdown-renderer),
[Reorderable](https://github.com/Calvin-LL/Reorderable), [ACRA](https://github.com/ACRA/acra)
(all Apache-2.0), and [Shizuku](https://github.com/RikkaApps/Shizuku-API) (MIT).

---

## License

Based on OpenMinis (GPL-3.0).

Trio is licensed under the **[GNU General Public License v3.0](LICENSE)**.
The Android sandbox uses PRoot (GPLv2), not iSH. Other platform sources and
dependencies remain in this repository and are outside the Android build
instructions above. See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for
the dependency inventory. The project license and third-party notices have not
been changed as part of the Android-focused documentation cleanup.

---

## Community

- **Telegram**: [Join the group](https://t.me/+2NzhOJuzRyI1YmM1)
- **Issues**: Bug reports, feature requests and discussion via
  [GitHub Issues](https://github.com/Sadab-Munshi/Trio/issues)

This repository is a mirror of a private development tree, so it **does not
accept pull requests** — there is nowhere for them to land. GitHub Issues are the
way to shape the Trio app; the separate [AwesomeMinis](https://github.com/OpenMinis/AwesomeMinis)
and [MinisSkills](https://github.com/OpenMinis/MinisSkills) community projects
accept contributions to their own catalogs. See [CONTRIBUTING.md](CONTRIBUTING.md).
