"""Verify the installed runtime index and contents, without unpacking the APK."""
from pathlib import PurePosixPath
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as apk:
    files = set(apk.namelist())
    if "assets/runtime.zip" in files:
        raise SystemExit("Legacy runtime archive is still packaged")
    prefix = "lib/arm64-v8a/"
    names = set()
    targets = set()
    for line in apk.read("assets/runtime.tsv").decode().splitlines():
        name, target = line.split("\t")
        path = PurePosixPath(target)
        if name in names or target in targets or path.is_absolute() or ".." in path.parts:
            raise SystemExit(f"Invalid runtime mapping: {line}")
        if not (target.startswith("runtime/") or ("/" not in target and target.startswith("lib"))):
            raise SystemExit(f"Unexpected runtime path: {target}")
        if not apk.getinfo(prefix + name).file_size:
            raise SystemExit(f"Empty runtime file: {name}")
        names.add(name)
        targets.add(target)
    for name in ("libcoreclr.so", "libhostfxr.so", "libmusl.so", "libstart.so"):
        if apk.read(prefix + name)[:4] != b"\x7fELF":
            raise SystemExit(f"Invalid native library: {name}")
    if "runtime/shirobot/ShiroBot" not in targets or not any(t.endswith("/System.Private.CoreLib.dll") for t in targets):
        raise SystemExit("Missing ShiroBot or CoreLib")
    print(f"Verified {len(names)} runtime files")
