# Building Trio for Android

This guide covers the Android app and its on-device Linux sandbox. The first
build includes native dependencies; complete the steps in order before running
Gradle.

## Requirements

| Tool | Version / notes |
|---|---|
| JDK | **17** |
| Android SDK | compileSdk 36, targetSdk 35, minSdk 26 |
| Android NDK | **r28+**; set `ANDROID_NDK_HOME` or install through the SDK Manager |
| CMake | **3.22.1**; install through the SDK Manager |
| Go + gomobile | **Go 1.25.5**; install `gomobile` and `gobind` at the `golang.org/x/mobile` version pinned in `deps/rclone-mobile/go.mod`, and add `$(go env GOPATH)/bin` to `PATH` |
| Shell tools | `curl`, `tar`, `make`, `awk`, `sed` |

Gradle comes from the wrapper (Gradle 8.11.1, AGP 8.7.3, Kotlin 2.1.0); do not
install it separately. Only `arm64-v8a` is built, so use an arm64 device or
emulator image.

## Install Go mobile binding tools

From the repository root after cloning, use the `golang.org/x/mobile` version
already pinned by the rclone module for both tools. Avoid unpinned installs:
they can require a newer Go toolchain than the one pinned by this repository.

```sh
MOBILE_VERSION="$(awk '$1 == "golang.org/x/mobile" { print $2; exit }' deps/rclone-mobile/go.mod)"
go install "golang.org/x/mobile/cmd/gomobile@${MOBILE_VERSION}"
go install "golang.org/x/mobile/cmd/gobind@${MOBILE_VERSION}"
export PATH="$(go env GOPATH)/bin:$PATH"
```

`gomobile bind` uses the pinned `gobind` from `PATH` and finds the Android NDK
through `ANDROID_NDK_HOME`.

## Clone and initialize PRoot

This Android build needs only `deps/proot`; avoid initializing unrelated
platform submodules when setting up an Android-only checkout.

```sh
git clone https://github.com/Sadab-Munshi/Trio.git
cd Trio
git submodule update --init deps/proot
```

For an existing checkout, run the same `git submodule update` command from the
repository root. The PRoot build also verifies the tracked Termux ELF loaders
in `src/android/app/src/main/jniLibs/arm64-v8a/`.

## Build-time customization

Optional provider values can be supplied in
`src/android/app/provider-customization.properties`; start from the example:

```sh
cp src/android/app/provider-customization.properties.example \
   src/android/app/provider-customization.properties
```

Leaving optional values empty is valid. A feature requiring a missing value
will report that at runtime.

`ANTHROPIC_OAUTH_IDENTIFIER_PROMPT` is only needed when using Claude OAuth
credentials rather than an Anthropic API key. The project does not ship a
value; API-key authentication and other providers do not require it.

## Build the native dependencies

Run these commands from the repository root:

```sh
./deps/build_proot.sh
./scripts/prepare_android_sandbox.sh
./deps/build_rclone_android.sh
mkdir -p src/android/app/libs
cp deps/build/rclone/rclone.aar src/android/app/libs/
```

- **PRoot:** `deps/build_proot.sh` builds static talloc and the PRoot fork with
the NDK. It stages `proot-aarch64` in the app assets and `libproot.so` in
`jniLibs/arm64-v8a/`; the two tracked loader libraries are verified as well.
  Android 10 and later restrict execution from app data directories. The
  sandbox therefore uses the loader libraries extracted to `nativeLibraryDir`
  to run guest binaries from the extracted root filesystem.
- **Alpine:** `scripts/prepare_android_sandbox.sh` downloads the Alpine 3.21.3
  aarch64 minirootfs to the app assets. At runtime, the app extracts it and
  overlays `assets/default_mount/`.
- **rclone:** `deps/build_rclone_android.sh` uses Go, gomobile, and the Android
  NDK to create `deps/build/rclone/rclone.aar`. Gradle consumes the AAR from
  `src/android/app/libs/`, so copy it there as shown above.
- **JNI libraries:** `pty_bridge`, the native crash handler, and `jieba_jni`
  are built from `src/android/app/src/main/cpp/` by CMake during the Gradle
  build; no separate command is needed.

Generated sandbox and rclone outputs are build artifacts; rerun the scripts
rather than committing them.

## Build the app

```sh
cd src/android
./gradlew :app:assembleDebug
./gradlew :app:installDebug  # requires a connected device
```

Release builds use the configured debug signing setup for local builds, so a
keystore is not required to produce an APK.

### Performance variant

The `perf` variant is non-debuggable and profileable, with minification
disabled. Developer tools are enabled by default for the profiling harness.
To disable the debug RPC server, streaming probes, and developer request log:

```sh
./gradlew -Ptrio.perfDevTools=false :app:assembleGithubPerf
./gradlew -Ptrio.perfDevTools=false :app:testGithubPerfUnitTest
```

The APK is `app/build/outputs/apk/github/perf/app-github-perf.apk`.
`trio.perfDevTools` applies only to `perf` and defaults to `true`. These flags
alone establish no performance or battery improvement; measure on the target
device with the same workload.

## Tests

```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:connectedAndroidTest  # requires a device or emulator
```

## Troubleshooting

**`deps/proot` is empty** — initialize this submodule with
`git submodule update --init deps/proot`.

**`Could not find :rclone:`** — the local AAR is missing. Run
`./deps/build_rclone_android.sh` and copy
`deps/build/rclone/rclone.aar` to `src/android/app/libs/`.

**`Android NDK not found`** — set `ANDROID_NDK_HOME` to an installed NDK r28+
path, or install the NDK and CMake through the SDK Manager.

**The app starts but the shell does not** — the sandbox assets are missing.
Rerun `./deps/build_proot.sh` and
`./scripts/prepare_android_sandbox.sh`, then rebuild.

**Every command returns `[Shell not running] (exit code: -1)`** — check that
`src/android/app/src/main/jniLibs/arm64-v8a/` contains `libproot-loader.so`
and `libproot-loader32.so`. If either is missing, rerun
`./deps/build_proot.sh`. Verify all PRoot libraries are packaged with:

```sh
unzip -l app-debug.apk | grep libproot
```

Starting the sandbox is not enough to verify PRoot; when testing this area,
run a command and check for exit code 0. A failed guest `execve` can otherwise
look like a healthy sandbox start in the logs.

**A feature reports a missing configuration value** — see [Build-time
customization](#build-time-customization).

## Licensing note

The repository's `LICENSE` remains GPL-3.0. The Android build uses PRoot, not
iSH. Review the dependency inventory in
[THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) before redistributing.
