"""Adapt only the disposable source tree from the two pinned git archives."""
from pathlib import Path
import re

for folder in ("src-orca/deps", "android/patches"):
    for patch in Path(folder).rglob("*.patch"):
        patch.write_bytes(patch.read_bytes().replace(b"\r\n", b"\n"))

deps = Path("android/deps/CMakeLists.txt")
text = deps.read_text()
text = text.replace("ProcessorCount(NPROC)", "set(NPROC 7)")
text = text.replace("set(SLIC3R_CAD ON)", "set(SLIC3R_CAD OFF)")
text = text.replace("dep_OCCT dep_SLVS ", "")
text = re.sub(r"include\(.+/(OCCT|SLVS)\.cmake\)", "", text)
# ExternalProject accepts local files. Keep URL_HASH validation in the CMake recipes.
text = text.replace("https://www.mpfr.org/mpfr-4.2.2/mpfr-4.2.2.tar.bz2", "")
deps.write_text(text)
for line in Path("/overlay/sources.lock").read_text().splitlines():
    name, sha, url = line.split()
    if name == "ndk.zip":
        continue
    found = False
    for file in [deps, *Path("src-orca/deps").glob("*/*.cmake")]:
        recipe = file.read_text()
        if url in recipe and sha in recipe:
            file.write_text(recipe.replace(url, "/cache/" + name))
            found = True
    if not found:
        raise ValueError("Review changed recipe for " + name)
