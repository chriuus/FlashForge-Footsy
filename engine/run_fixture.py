"""Run a previously reviewed converted fixture via USB, never a raw download."""
import argparse
import base64
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import zipfile
from paths import verify_recipes

APP = "com.chriuus.footsy.probe"
FILES = ("cache/orca-test.3mf", "cache/orca-test.txt", "cache/orca-test.gcode")


def inspect(raw, digest):
    if hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError("Fixture changed since review")
    with zipfile.ZipFile(io.BytesIO(raw)) as zip_file:
        if len(zip_file.infolist()) > 135 or sum(f.file_size for f in zip_file.infolist()) > 192 << 20:
            raise ValueError("Fixture too large")
        settings = json.loads(zip_file.read("Metadata/project_settings.config"))
        if (settings.get("printer_settings_id") != "Flashforge Creator 5 0.4"
                or settings.get("nozzle_diameter") != ["0.4"] * 4
                or settings.get("printable_area") != ["0x0", "256x0", "256x256", "0x256"]
                or settings.get("gcode_flavor") != "klipper"
                or settings.get("gcode_skip_config_block") != "0"
                or settings.get("enable_arc_fitting") != "disabled"):
            raise ValueError("Expected a reviewed Creator 5 conversion")
        if any(re.search("token|api_key|password|serial|auth|device_id|post_process|plugin|print_host", k, re.I)
               and v for k, v in settings.items()):
            raise ValueError("Unexpected connection or executable settings")
        for name in ("_rels/.rels", "3D/_rels/3dmodel.model.rels"):
            data = zip_file.read(name)
            if b"External" in data or b"<!" in data:
                raise ValueError("Unexpected relationship")
        if zip_file.testzip():
            raise ValueError("Bad CRC")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("sha256")
    parser.add_argument("output", type=Path)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--plate", type=int, default=1)
    args = parser.parse_args()
    if not 1 <= args.plate <= 128 or args.output.exists() or args.output.suffix != ".gcode":
        raise ValueError("Check plate number and choose a new .gcode output")
    if args.fixture.stat().st_size > 128 << 20:
        raise ValueError("Archive too large")
    raw = args.fixture.read_bytes()
    inspect(raw, args.sha256)

    def adb(*cmd, **kw):
        return subprocess.run(["adb", "-s", args.serial, *cmd], **kw)

    for path in (*FILES, "cache/orca-probe"):
        if adb("shell", "run-as", APP, "test", "-e", path).returncode != 1:
            raise RuntimeError("Check the debug installation and clean the previous job first")
    try:
        for path, data in zip(FILES, (raw, f"{args.sha256} {args.plate}".encode())):
            adb("shell", "-T", "run-as", APP, "sh", "-c", f"'base64 -d > {path}'",
                input=base64.b64encode(data), check=True)
        result = adb("shell", "am", "instrument", "-w", "-e", "class",
                     "org.footsy.app.OrcaProbe#testConvertedPlate",
                     APP + ".test/android.test.InstrumentationTestRunner",
                     stdout=subprocess.PIPE, check=True)
        print(result.stdout.decode(errors="replace"), flush=True)
        match = re.search(rb"Orca plate=\d+ ms=\d+ bytes=(\d+)", result.stdout)
        if not match or b"OK (1 test)" not in result.stdout:
            raise RuntimeError("Device test did not complete")
        with args.output.open("xb") as out:
            adb("exec-out", "run-as", APP, "cat", FILES[2], stdout=out, check=True)
        if args.output.stat().st_size != int(match[1]):
            raise IOError("Incomplete debug output")
        verify_recipes(io.BytesIO(raw), args.output)
    finally:
        adb("shell", "run-as", APP, "rm", "-f", *FILES, check=True)


if __name__ == "__main__":
    main()
