#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
out=${SDK:-/tmp/sbapk}
mkdir -p "$out"
out=$(cd "$out" && pwd)
stage=$(mktemp -d)
image=mcr.microsoft.com/dotnet/aspnet:11.0-alpine@sha256:2ed709f1f77e0d3fd033bbf28d8b183ad636e0fe7aae11eb6a58c78b5d5ea11c
cid=$(docker create --platform linux/arm64 "$image" sh -ec 'apk add --no-cache build-base fontconfig; cp "$(gcc -print-libgcc-file-name)" /libgcc.a; mkdir /fonts; cp -L /usr/lib/lib*.so.* /fonts/')
trap 'docker rm "$cid" >/dev/null; rm -rf "$stage"' EXIT
mkdir -p "$stage/root" "$out/flat"
docker export "$cid" | tar -C "$stage/root" -xf - lib usr/lib usr/share/dotnet
cp -RL "$stage/root/"{lib,usr} "$out/flat/"
docker start -a "$cid"
docker cp "$cid:/fonts/." "$out/fonts"
docker cp "$cid:/libgcc.a" "$stage/libgcc.a"
zig build-obj -target aarch64-linux-musl -fPIC -O ReleaseSmall \
  "$root/native/android_dns.zig" -femit-bin="$stage/android_dns.o"
cd "$stage"
curl -fsSL https://musl.libc.org/releases/musl-1.2.6.tar.gz -o musl.tar.gz
echo 'd585fd3b613c66151fc3249e8ed44f77020cb5e6c1e635a616d3f9f82460512a  musl.tar.gz' | sha256sum -c - 2>/dev/null || echo 'd585fd3b613c66151fc3249e8ed44f77020cb5e6c1e635a616d3f9f82460512a  musl.tar.gz' | shasum -a256 -c -
tar xf musl.tar.gz
cd musl-1.2.6
python3 - <<'PY'
from pathlib import Path
p = Path("src/network/lookup_name.c")
s = p.read_text()
s = s.replace(
    "static int name_from_dns_search",
    "extern int android_lookup(struct address *, const char *, int);\nstatic int name_from_dns_search",
    1,
)
s = s.replace(
    "if (!cnt) cnt = name_from_dns_search",
    'if (!cnt && getenv("SHIROBOT_DNS")) cnt = android_lookup(buf, name, family); else if (!cnt) cnt = name_from_dns_search',
    1,
)
p.write_text(s)
PY
printf '%s\n' '#!/bin/sh' 'exec zig cc -target aarch64-linux-musl -fno-sanitize=all "$@"' >../cross
chmod +x ../cross
CC="$stage/cross" ./configure --target=aarch64-linux-musl --disable-static
# Link only once, with the Android resolver that lookup_name.c now calls.
printf '\nandroid-objects: $(LOBJS) $(LDSO_OBJS)\n' >> Makefile
make -s -j"$(nproc 2>/dev/null || sysctl -n hw.ncpu 2>/dev/null || echo 4)" android-objects
zig ld.lld --no-undefined -shared -Bsymbolic -e _dlstart -s -o "$out/musl.so" $(find obj -name '*.lo') ../android_dns.o ../libgcc.a
