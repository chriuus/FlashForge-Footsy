"""Collect the license texts of everything in the full app, from the exact sources it is built from.

python3 -B engine/licenses.py private/orca/cache private/orca/input/engine.tar app/src/main/assets/licenses.json
"""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import json
import re
import sys
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parent.parent
# Archives are named by version, so the project is written here.
NAMES = {
    "gmp-": "GMP", "mpfr-": "MPFR", "openssl-": "OpenSSL", "freetype-": "FreeType", "v1.2.13": "zlib", "v1.6.59": "libpng",
    "expat-": "Expat", "3.2.0": "libjpeg-turbo", "boost-": "Boost", "v1.3.0": "cereal", "v8.0.2": "Qhull", "v2021.5.0": "oneTBB",
    "v1.17.0": "c-blosc", "v2.5.5": "OpenEXR", "a68fd58": "OpenVDB", "eigen-": "Eigen", "CGAL-": "CGAL", "v2.5.0": "NLopt",
    "1.0.zip": "libnoise", "1.5.7": "Draco", "v5.4.3": "Assimp", "4.14.0": "OpenCV", "4d87045": "SolveSpace library", "V8_0_1": "Open CASCADE",
}
WANTED = re.compile(r"(licen[sc]es?|copying|copyright)([._-][\w.]+)?|ftl\.txt", re.I)
SKIP = re.compile(r"commercial|rfl|change_notice|readme|\.rtf$|testimages|/dox/", re.I)
SOURCE = re.compile(r"\.(h|hpp|c|cc|cpp|hxx)$", re.I)
NOTICE = re.compile(r"copyright|public domain|licen[sc]e", re.I)

# From github.com/h2non/semver.c
SEMVER = """The MIT License

Copyright (c) Tomás Aparicio

Permission is hereby granted, free of charge, to any person
obtaining a copy of this software and associated documentation
files (the "Software"), to deal in the Software without
restriction, including without limitation the rights to use,
copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the
Software is furnished to do so, subject to the following
conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
OTHER DEALINGS IN THE SOFTWARE."""


def files(path):
    """Names and a reader for a zip or tar archive."""
    if zipfile.is_zipfile(path):
        archive = zipfile.ZipFile(path)
        return [n for n in archive.namelist() if not n.endswith("/")], archive.read
    archive = tarfile.open(path)
    members = {m.name: m for m in archive.getmembers() if m.isfile()}
    return list(members), lambda name: archive.extractfile(members[name]).read()


def clean(data):
    return "\n".join(line.rstrip() for line in data.decode("utf-8", "replace").replace("\f", "\n").splitlines()).strip()


def header(text):
    """The first comment of a source file that states its license."""
    for found in re.finditer(r"/\*.*?\*/|(?:^[ \t]*//[^\n]*\n)+", text[:60000], re.S | re.M):
        if NOTICE.search(found[0]) and len(found[0]) > 80:
            return "\n".join(re.sub(r"^[ \t]*(/\*+!?|\*+/|\*|//+!?)?[ \t]?|\*+/$", "", line).rstrip() for line in found[0].splitlines()).strip()
    return None


def notices(names, read, depth):
    """License files near the top of a project, or else the notices in its sources."""
    own = sorted(n for n in names if WANTED.fullmatch(n.split("/")[-1]) and n.count("/") <= depth and not SKIP.search(n))
    own += sorted(n for n in names if re.search(r"/licenses/[^/]+\.txt$", n, re.I) and n.count("/") <= depth + 1 and n not in own and not SKIP.search(n))
    if own:
        return [clean(read(n)) for n in own]
    found = []
    for name in sorted(n for n in names if SOURCE.search(n)):
        text = header(clean(read(name)))
        if text and text not in found:
            found.append(text)
    return found[:6]


def llvm(ndk):
    """The Android NDK links its C++ library into the app."""
    text = zipfile.ZipFile(ndk).read("android-ndk-r28c/NOTICE.toolchain").decode("utf-8", "replace")
    start = text.index("The LLVM Project is under the Apache License v2.0 with LLVM Exceptions")
    return clean(text[start:start + 16000].encode())


def collect(cache, engine):
    agpl = clean((ROOT / "LICENSE").read_bytes())
    mixer = (ROOT / "app/src/main/resources/org/footsy/app/mixer.txt").read_bytes().replace(b"\r", b"").split(b"\n")
    parts = [(name, [agpl]) for name in ("Footsy", "OrcaSlicer", "OrcaStudio Android", "FF-3MF-Converter")]
    parts += [("FilamentMixer", [clean(b"\n".join(line[2:] for line in mixer if line.startswith(b"#")))]),
              ("Clipper2", [clean((ROOT / "app/src/main/cpp/clipper2/LICENSE_1_0.txt").read_bytes())])]
    archives = [p for p in sorted(cache.iterdir()) if not p.name.startswith("ndk")]

    def archive(path):
        name, = (n for start, n in NAMES.items() if path.name.startswith(start))
        return name, notices(*files(path), 2 if name == "FreeType" else 1)

    with ThreadPoolExecutor(6) as pool:
        parts += pool.map(archive, archives)
    names, read = files(engine)
    folders = sorted({n.split("/")[1] for n in names if n.startswith("deps_src/") and n.count("/") > 1})
    parts += [(f, notices([n for n in names if n.startswith(f"deps_src/{f}/")], read, 2)) for f in folders]
    # Part of Orca itself, a library whose copy in Orca has no notice, and one that is listed already.
    parts = [(n, [SEMVER] if n == "semver" else t) for n, t in parts if n not in ("hints", "clipper2")]
    empty = [name for name, texts in parts if not texts]
    if empty:
        raise ValueError(f"No license found for {empty}")
    apache = next(t for _, texts in parts for t in texts if "Apache License" in t[:200])
    parts += [("Gson", ["Copyright 2008 Google Inc.", apache]),
              ("Kotlin", ["Copyright 2010-2024 JetBrains s.r.o. and Kotlin Programming Language contributors", apache]),
              ("LLVM C++ library", [llvm(cache / "ndk.zip")])]
    # Many projects share a text, so every text is kept once.
    known, texts, listed = {}, [], []
    for name, own in sorted(parts, key=lambda p: (p[0] != "Footsy", p[0].lower())):
        numbers = []
        for text in own:
            key = " ".join(text.split())
            if key not in known:
                known[key] = len(texts)
                texts.append(text)
            if known[key] not in numbers:
                numbers.append(known[key])
        listed.append(dict(name=name, texts=numbers))
    return dict(parts=listed, texts=texts)


if __name__ == "__main__":
    result = collect(Path(sys.argv[1]), Path(sys.argv[2]))
    Path(sys.argv[3]).write_text(json.dumps(result, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    print(len(result["parts"]), "projects,", len(result["texts"]), "texts")
