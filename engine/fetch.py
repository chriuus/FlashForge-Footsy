"""Download only pinned source archives and the NDK. Run on the build host."""
import concurrent.futures
import hashlib
from pathlib import Path
import subprocess
import sys

cache = Path(sys.argv[1])
cache.mkdir(exist_ok=True, parents=True)


def digest(path):
    with path.open("rb") as stream:
        h = hashlib.sha256()
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(chunk)
        return h.hexdigest()


def fetch(entry):
    name, expected, url = entry.split()
    if Path(name).name != name or not url.startswith("https://"):
        raise ValueError(name)
    target = cache / name
    if target.is_file() and digest(target) == expected:
        return
    partial = cache / (name + ".part")
    subprocess.run(["curl", "-q", "-fsSL", "--proto", "=https", "--retry", "2",
                    "--max-time", "1800", "-o", str(partial), url], check=True)
    if digest(partial) != expected:
        raise ValueError("Unexpected SHA-256 for " + name)
    partial.replace(target)
    print("Verified", name, flush=True)


entries = Path(__file__).with_name("sources.lock").read_text().splitlines()
with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
    list(pool.map(fetch, entries))
