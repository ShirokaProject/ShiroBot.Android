#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
build_type=${BUILD_TYPE:-debug}
case "$build_type" in
  debug) task=assembleDebug ;;
  release) task=assembleRelease ;;
  *) echo "BUILD_TYPE must be debug or release" >&2; exit 1 ;;
esac
sdk=${SDK:-/tmp/sbapk}
runtime=${RUNTIME:-$sdk/flat}
bot=${BOT:-/tmp/sbmusl/bot}
bot=$(cd "$bot" && pwd)
runtime=$(cd "$runtime" && pwd)

if [ -z "${JAVA_HOME:-}" ]; then
  for cand in \
    /usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home \
    /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
    /usr/lib/jvm/java-21-openjdk* \
    /usr/lib/jvm/java-17-openjdk* \
    /Library/Java/JavaVirtualMachines/*/Contents/Home; do
    if [ -x "$cand/bin/java" ]; then
      export JAVA_HOME="$cand"
      export PATH="$JAVA_HOME/bin:$PATH"
      break
    fi
  done
fi

key=$root/debug.jks
if [[ "$build_type" != release || "${UNSIGNED_RELEASE:-0}" != 1 ]]; then
  test -f "$key" || keytool -genkeypair -keystore "$key" -storepass android -keypass android -alias debug -keyalg RSA -validity 3650 -dname CN=ShiroBotDebug
fi

# Resolve Android SDK root (supports standard ANDROID_HOME/ANDROID_SDK_ROOT or lightweight SDK dir)
sdk_root=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
if [ -z "$sdk_root" ] || [ ! -d "$sdk_root/platforms/android-35" ]; then
  sdk_root=$sdk/sdk-root
  mkdir -p "$sdk_root/platforms" "$sdk_root/build-tools" "$sdk_root/licenses"
  ln -sfn "$sdk/android-35" "$sdk_root/platforms/android-35"
  ln -sfn "$sdk/android-15" "$sdk_root/build-tools/35.0.0"
  printf '\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e\n' > "$sdk_root/licenses/android-sdk-license"
fi
printf 'sdk.dir=%s\n' "$sdk_root" > "$root/local.properties"

# Prepare native libraries (musl loader + launcher)
jni_dir=$root/app/src/main/jniLibs/arm64-v8a
assets_dir=$root/app/src/main/assets
mkdir -p "$jni_dir" "$assets_dir"
cp "${MUSL:-$sdk/musl.so}" "$jni_dir/libmusl.so"
if command -v zig >/dev/null 2>&1; then
  ZIG_GLOBAL_CACHE_DIR=${ZIG_GLOBAL_CACHE_DIR:-$sdk/cache} zig build-exe \
    -target aarch64-linux-musl -lc -dynamic -fPIE -rdynamic -fstrip -O ReleaseSafe \
    "$root/native/launcher.zig" -femit-bin="$jni_dir/libstart.so"
elif [ -n "${LIBSTART:-}" ] && [ -f "$LIBSTART" ]; then
  cp "$LIBSTART" "$jni_dir/libstart.so"
elif [ -f "$root/ShiroBot.apk" ]; then
  unzip -qo -j "$root/ShiroBot.apk" lib/arm64-v8a/libstart.so -d "$jni_dir"
else
  echo "zig not found and no prebuilt libstart.so available" >&2
  exit 1
fi

# Pack runtime.zip asset (set SKIP_RUNTIME_ZIP=1 for fast UI-only rebuilds)
if [ "${SKIP_RUNTIME_ZIP:-0}" != "1" ] || [ ! -f "$assets_dir/runtime.zip" ]; then
  stage=$(mktemp -d)
  trap 'rm -rf "$stage"' EXIT
  mkdir -p "$stage/payload/data"
  cp -R "$runtime/usr/share/dotnet" "$stage/payload/runtime"
  mkdir -p "$stage/payload/runtime/shirobot"
  cp "$runtime"/usr/lib/lib{crypto.so.3,ssl.so.3,gcc_s.so.1,stdc++.so.6,z.so.1} "$stage/payload/"
  if [ -f "$bot/ShiroBot" ]; then
    cp "$bot/ShiroBot" "$stage/payload/runtime/shirobot/ShiroBot"
  else
    mkdir -p "$stage/payload/runtime/app"
    cp "$bot"/*.dll "$bot"/ShiroBot.{deps,runtimeconfig}.json "$stage/payload/runtime/app/"
  fi
  cp "${FONTS:-$sdk/fonts}"/lib{fontconfig.so.1,freetype.so.6,expat.so.1,brotlicommon.so.1,brotlidec.so.1,bz2.so.1,png16.so.16} "$stage/payload/"
  native_dir=${NATIVE:-$bot/runtimes/linux-musl-arm64/native}
  if [ -d "$native_dir" ]; then
    cp "$native_dir"/lib{SkiaSharp,HarfBuzzSharp}.so "$stage/payload/" 2>/dev/null || true
  fi
  rm -f "$assets_dir/runtime.zip"
  (cd "$stage/payload" && zip -q0r "$assets_dir/runtime.zip" .)
fi

# Build signed APK via Gradle (BUILD_TYPE=release for a non-debuggable APK)
cd "$root"
if [ -x "$root/gradlew" ]; then
  "$root/gradlew" "$task" --no-daemon
else
  gradle "$task" --no-daemon
fi

if [[ "$build_type" == release && "${UNSIGNED_RELEASE:-0}" == 1 ]]; then
  cp "$root/app/build/outputs/apk/release/app-release-unsigned.apk" "$root/ShiroBot-unsigned.apk"
  exit 0
fi
cp "$root/app/build/outputs/apk/$build_type/app-$build_type.apk" "$root/ShiroBot.apk"
if [ -x "$sdk_root/build-tools/35.0.0/apksigner" ]; then
  "$sdk_root/build-tools/35.0.0/apksigner" verify "$root/ShiroBot.apk"
fi
