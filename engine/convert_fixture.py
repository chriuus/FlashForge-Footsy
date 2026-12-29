"""Stage a private source and separately reviewed target. No slicing or printer access."""
import argparse
import base64
import hashlib
from pathlib import Path
import re
import subprocess

APP = "com.chriuus.footsy.probe"
FILES = ("cache/convert.3mf", "cache/target.json", "cache/convert.txt", "cache/converted.3mf")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("target", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--plate", type=int, choices=range(1, 65))
    args = parser.parse_args()
    if args.output.exists() or args.output.suffix.lower() != ".3mf":
        raise ValueError("Choose a new 3MF output path")
    if args.source.stat().st_size > 128 << 20 or args.target.stat().st_size > 1 << 20:
        raise ValueError("Fixture too large")
    inputs = [args.source.read_bytes(), args.target.read_bytes()]
    ticket = " ".join(hashlib.sha256(data).hexdigest() for data in inputs).encode()
    if args.plate:
        ticket += f" {args.plate}".encode()

    def adb(*cmd, **kw):
        return subprocess.run(["adb", "-s", args.serial, *cmd], **kw)

    for name in (*FILES, "cache/convert-work"):
        if adb("shell", "run-as", APP, "test", "-e", name).returncode != 1:
            raise RuntimeError("Check the probe installation and previous job")
    try:
        for path, data in zip(FILES, [*inputs, ticket]):
            adb("shell", "-T", "run-as", APP, "sh", "-c", f"'base64 -d > {path}'",
                input=base64.b64encode(data), check=True)
        result = adb("shell", "am", "instrument", "-w", "-e", "class",
                     "org.footsy.app.OrcaProbe#testConvertOriginal",
                     APP + ".test/android.test.InstrumentationTestRunner",
                     stdout=subprocess.PIPE, check=True)
        print(result.stdout.decode(errors="replace"), flush=True)
        match = re.search(rb"Converted ms=\d+ bytes=(\d+)", result.stdout)
        if not match or b"OK (1 test)" not in result.stdout:
            raise RuntimeError("Conversion did not complete")
        with args.output.open("xb") as out:
            adb("exec-out", "run-as", APP, "cat", FILES[-1], stdout=out, check=True)
        if args.output.stat().st_size != int(match[1]):
            raise IOError("Incomplete test output")
    finally:
        adb("shell", "run-as", APP, "rm", "-f", *FILES, check=True)


if __name__ == "__main__":
    main()
