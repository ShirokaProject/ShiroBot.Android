# ShiroBot.Android

ARM64 Android host for ShiroBot (`org.shiroka.bot`), built with Kotlin + Material 3 Expressive (MDC-Android 1.14) and running single-file .NET 11 CoreCLR directly via musl libc.

## Structure

```text
├── app/         # Android Kotlin + Material 3 Expressive module (Gradle, src/main/kotlin)
├── native/      # Native musl single-file launcher & Android DNS bridge (Zig 0.17)
└── scripts/     # Cross-platform build & runtime packaging scripts
```

## Prerequisites

- JDK 17 or 21
- Android SDK 35 (`platforms/android-35`, `build-tools/35.0.0`, via `ANDROID_HOME` or `SDK`)
- Zig 0.17+ (for cross-compiling `native/*.zig` to `aarch64-linux-musl`)
- Docker (only needed when rebuilding the musl/.NET runtime via `scripts/runtime.sh`)

Works on Linux, macOS, and Windows (WSL / Git Bash for shell scripts, or `./gradlew` directly).

## Build

```bash
# 1. (Optional) Build musl + Alpine .NET 11 ARM64 runtime once
SDK=/path/to/sdk bash scripts/runtime.sh

# 2. Pack runtime + single-file ShiroBot host and build APK via Gradle
SDK=/path/to/sdk RUNTIME=/path/to/flat BOT=/path/to/ShiroBot-Release bash scripts/build.sh

# Fast UI-only rebuild after runtime.zip is already packaged
SKIP_RUNTIME_ZIP=1 SDK=/path/to/sdk RUNTIME=/path/to/flat BOT=/path/to/ShiroBot-Release bash scripts/build.sh
# or directly:
./gradlew assembleDebug
```

Debug signing uses a local `debug.jks` (not tracked in Git; do not ship debug keys for release). Bump `Bot.READY_MARKER` when changing the bundled runtime payload.

## License

GPL-3.0. See [LICENSE](LICENSE). Bundled musl copyright notice is in [native/musl-COPYRIGHT](native/musl-COPYRIGHT).
