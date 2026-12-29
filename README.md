# ShiroBot.Android

ARM64 Android host for ShiroBot (`org.shiroka.bot`), built with Kotlin + Material 3 Expressive (MDC-Android 1.14) and running single-file .NET 11 CoreCLR directly via musl libc.

## Structure

```text
├── app/         # Android Kotlin + Material 3 Expressive module (Gradle, src/main/kotlin)
├── native/      # Native musl single-file launcher & Android DNS bridge (Zig 0.17)
└── scripts/     # Cross-platform build & runtime packaging scripts
```

## Prerequisites

- JDK 17 or 21 and Python 3.9+
- Android SDK 35 (`platforms/android-35`, `build-tools/35.0.0`, via `ANDROID_HOME` or `SDK`)
- Zig 0.17+ (for cross-compiling `native/*.zig` to `aarch64-linux-musl`)
- Docker (only needed by `scripts/runtime.sh` to extract the official .NET runtime and build the adapted musl)

Works on Linux, macOS, and Windows (WSL / Git Bash for shell scripts, or `./gradlew` directly).

## Build

```bash
# 1. (Optional) Build adapted musl and extract the official Alpine .NET 11 ARM64 runtime once
SDK=/path/to/sdk bash scripts/runtime.sh

# 2. Pack runtime + single-file ShiroBot host and build APK via Gradle
SDK=/path/to/sdk RUNTIME=/path/to/flat BOT=/path/to/ShiroBot-Release bash scripts/build.sh

# Non-debuggable APK (uses the project's existing local signing key)
BUILD_TYPE=release SDK=/path/to/sdk RUNTIME=/path/to/flat BOT=/path/to/ShiroBot-Release bash scripts/build.sh

# Fast UI-only rebuild after the runtime files have been staged
SKIP_RUNTIME_PACK=1 SDK=/path/to/sdk RUNTIME=/path/to/flat BOT=/path/to/ShiroBot-Release bash scripts/build.sh
# or directly:
./gradlew assembleDebug
```

Both build types currently use a local `debug.jks` (not tracked in Git). Configure a dedicated release keystore for production distribution; never upload keystores. Bump `Bot.READY_MARKER` when changing the bundled runtime payload.

`BOT` must point to an extracted `shirobot-host-linux-musl-arm64-framework-dependent.zip` or an equivalent local publish. To build the host and Dashboard from sibling source repositories, use `scripts/prepare.sh` instead. The APK supplies .NET separately; Dashboard self-update replaces only the host and requires a compatible release containing the Android host integration.

## Runtime installation

Android extracts the ARM64 payload into the installed native library directory. The app uses the bundled `runtime.tsv` index to recreate the .NET directory layout with links. CoreCLR resolves its own real path to find System.Private.CoreLib.dll, so the app copies only libcoreclr.so into that layout. The first service start also initializes the .NET bundle cache. No runtime download or runtime.zip extraction is required.

## Beta builds

Push a `v*` tag (for example `v0.0.3`) to build the pinned ShiroBot and Dashboard commits from source, sign the ARM64 release APK, and publish a GitHub pre-release with the APK and SHA-256 checksum. `app/build.gradle.kts` `versionName` must match the tag without the leading `v`.

The repository needs an `ANDROID_KEYSTORE_BASE64` Actions secret containing the base64-encoded `debug.jks` used by existing releases (for example `base64 < debug.jks`), so installed test builds can be upgraded in place. Keep signing keys out of the repository.

Running **Android beta** from GitHub Actions with an empty `tag` input only builds and uploads the unsigned artifact.

The app starts ShiroBot with `--supervised` and handles exit code 75. It passes a JSON argument array in `SHIROBOT_HOST_LAUNCHER` for update checks. Use a host that supports both options.

## License

GPL-3.0. See [LICENSE](LICENSE). Bundled musl copyright notice is in [native/musl-COPYRIGHT](native/musl-COPYRIGHT).
