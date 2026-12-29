"""Flatten the runtime for Android's lib/<abi>/ installer, retaining its .NET layout in an index."""
from pathlib import Path
import shutil
import sys

payload, jni, assets = map(Path, sys.argv[1:])
files = sorted(p for p in payload.rglob("*") if p.is_file())
if not any((payload / path).is_file() for path in ("runtime/shirobot/ShiroBot", "runtime/app/ShiroBot.dll")):
    raise SystemExit("Missing ShiroBot host")
index = assets / "runtime.tsv"
if index.exists():
    for line in index.read_text(encoding="utf-8").splitlines():
        name = line.split("\t", 1)[0]
        if Path(name).name == name and name.startswith("lib") and name.endswith(".so"):
            (jni / name).unlink(missing_ok=True)
entries = []
for i, source in enumerate(files):
    relative = source.relative_to(payload).as_posix()
    if not (relative.startswith("runtime/") or ("/" not in relative and relative.startswith("lib"))):
        raise SystemExit(f"Unexpected runtime file: {relative}")
    name = source.name if source.match("lib*.so") else f"libsb_runtime_{i:04d}.so"
    shutil.copyfile(source, jni / name)
    entries.append(f"{name}\t{relative}\n")
index.write_text("".join(entries), encoding="utf-8")
