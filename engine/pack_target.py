"""Pack reviewed local converter presets for private Android tests. No project input."""
from pathlib import Path
import json
import re
import sys


def pack(root):
    def read(kind):
        path = root / kind / "creator-5-opencreator.json"
        if not path.is_file():
            path, = (path.parent / path.stem).glob("*.json")
        return json.loads(path.read_text(encoding="utf-8-sig"))

    template = read("templates")["config"]
    machine = read("machines")
    process, = read("processes")
    base = template | machine | process["config"]
    base.pop("bbl_use_printhost", None)
    if base["printer_settings_id"] != "Flashforge Creator 5 0.4" or base["nozzle_diameter"] != ["0.4"] * 4:
        raise ValueError("Unreviewed machine")
    materials = {}
    for material, preset in (("PLA", "Generic PLA @Flashforge"), ("PETG", "Flashforge HS PETG @FF C5")):
        entry, = (f for f in read("filaments") if f["name"] == preset and f["type"] == material)
        values = entry["config"].copy()
        values.pop("compatible_printers", None)
        values["filament_settings_id"] = [preset]
        for key, value in template.items():
            if isinstance(value, list) and key not in ("required_nozzle_HRC", "complete_print_exhaust_fan_speed"):
                values.setdefault(key, value)
                base.pop(key, None)
        if any(not isinstance(v, list) or len(set(v)) != 1 for v in values.values()):
            raise ValueError("Expected resolved per-filament values")
        materials[material] = {k: v[0] for k, v in values.items()}
    for settings in [base, *materials.values()]:
        if any(re.search(r"token|api_key|password|serial|authorization|device_id|post_process|plugin|print_host|url", k, re.I)
               for k in settings):
            raise ValueError("Connection or executable setting in target")
    text = json.dumps(dict(base=base, materials=materials), ensure_ascii=False, separators=(",", ":"))
    if re.search(r"https?://|(?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z]:[\\/]", text):
        raise ValueError("Private path or address in target")
    return text


if __name__ == "__main__":
    packed = pack(Path(sys.argv[1]))
    with Path(sys.argv[2]).open("x", encoding="utf8") as dest:
        dest.write(packed)
