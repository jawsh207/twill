#!/usr/bin/env python3
"""
Collects the license texts of everything built into the Delta Chat core, for the app's open
source licenses page.

The core is written in Rust and is linked, with all the libraries it uses, into Twill's
libtwill_deltachat.so. Those libraries' licenses (mostly MIT and BSD) ask for their text to go
with the app. This reads the list of libraries from the core's own lock file, for the phone
Twill is built for, and copies the license files out of each one's source, writing identical
texts once.

Run from the repo root, with Rust and a network connection (the "Update dependency checksums and
licenses" workflow does it):  python3 scripts/collect-deltachat-licenses.py
Writes config/licenses/deltachat-libraries.txt, which messaging.licenses.gradle.kts puts on the page.
Run it again after changing the core's version in scripts/build-deltachat-core.sh.
"""
import json
import os
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "config/licenses/deltachat-libraries.txt"
SRC = ROOT / "build/deltachat-core"
TARGET = "aarch64-linux-android"
LICENSE_FILE = re.compile(r"^(licen[sc]e|copying|copyright|notice|unlicense)([-_.].*)?$", re.I)
SOURCE_CODE = {".rs", ".c", ".h", ".py", ".pl", ".pm", ".pod", ".toml", ".json"}
# Build-time crates that carry C code which ends up in the library.
CARRIES_CODE = {"openssl-src"}
SKIPPED = {".git", "tests", "test", "target", "fuzz", "external"}

script = (ROOT / "scripts/build-deltachat-core.sh").read_text()
version = re.search(r'^VERSION="(.+)"', script, re.M).group(1)
commit = re.search(r'^COMMIT="(.+)"', script, re.M).group(1)

if not (SRC / ".git").is_dir():
    subprocess.run(["git", "clone", "--quiet", "--depth", "1", "--branch", f"v{version}",
                    "https://github.com/chatmail/core.git", str(SRC)], check=True)
head = subprocess.run(["git", "-C", str(SRC), "rev-parse", "HEAD"], check=True,
                      capture_output=True, text=True).stdout.strip()
if head != commit:
    sys.exit(f"v{version} is {head}, expected {commit}")

meta = json.loads(subprocess.run(
    ["cargo", "metadata", "--locked", "--format-version", "1", "--filter-platform", TARGET],
    cwd=SRC, check=True, capture_output=True, text=True).stdout)
packages = {p["id"]: p for p in meta["packages"]}
nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}


def is_macro(package):
    """True for procedural macros, which run during the build and aren't in the app."""
    return any("proc-macro" in t["kind"] for t in package["targets"])


todo = [p["id"] for p in meta["packages"] if p["name"] == "deltachat_ffi"]
if not todo:
    sys.exit("deltachat_ffi not found")
seen = set()
while todo:
    current = todo.pop()
    if current in seen:
        continue
    seen.add(current)
    for dep in nodes[current]["deps"]:
        package = packages[dep["pkg"]]
        shipped = any(k["kind"] is None for k in dep["dep_kinds"])
        if (shipped and not is_macro(package)) or package["name"] in CARRIES_CODE:
            todo.append(dep["pkg"])

texts = {}  # license text -> the libraries it belongs to
without = []
libraries = sorted((packages[i] for i in seen if packages[i]["source"]),
                   key=lambda p: (p["name"], p["version"]))
for package in libraries:
    label = f'{package["name"]} {package["version"]} ({package["license"] or "see text"})'
    folder = pathlib.Path(package["manifest_path"]).parent
    found = []
    for base, dirs, files in os.walk(folder):
        # "external" is where OpenSSL keeps the Perl tools it is built with, which aren't in the app.
        dirs[:] = sorted(d for d in dirs if d not in SKIPPED)
        for name in sorted(files):
            path = pathlib.Path(base, name)
            if LICENSE_FILE.match(name) and path.suffix.lower() not in SOURCE_CODE:
                found.append(path)
    if not found:
        authors = ", ".join(package["authors"]) or "its contributors"
        without.append(f'{label}, by {authors}: {package["repository"] or ""}'.rstrip(": "))
    for path in found:
        text = path.read_text(encoding="utf-8", errors="replace").replace("\r\n", "\n").strip()
        owners = texts.setdefault(text, [])
        if text and label not in owners:
            owners.append(label)
texts.pop("", None)

line = "=" * 76
parts = [f"Libraries built into the Delta Chat core {version}, with their license texts."]
if without:
    parts.append("These come without a license file of their own; their license is named in brackets:\n\n"
                 + "\n".join(f"- {w}" for w in without))
for text, owners in sorted(texts.items(), key=lambda item: item[1][0]):
    parts.append(line + "\n" + "\n".join(owners) + "\n" + line + "\n\n" + text)
OUT.parent.mkdir(parents=True, exist_ok=True)
OUT.write_text("\n\n".join(parts) + "\n", encoding="utf-8")
print(f"{len(libraries)} libraries, {len(texts)} different texts, {len(without)} without a file")
