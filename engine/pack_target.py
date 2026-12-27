"""Pack reviewed local converter presets for private Android tests. No project input."""
from pathlib import Path
import json
import re
import sys


# Numbers a brand may change. Everything else, above all G-code, stays with the reviewed profile.
BRAND_KEYS = """nozzle_temperature nozzle_temperature_initial_layer nozzle_temperature_range_low nozzle_temperature_range_high
    hot_plate_temp hot_plate_temp_initial_layer textured_plate_temp textured_plate_temp_initial_layer temperature_vitrification
    filament_flow_ratio filament_max_volumetric_speed filament_density filament_cost pressure_advance enable_pressure_advance
    fan_min_speed fan_max_speed overhang_fan_speed overhang_fan_threshold close_fan_the_first_x_layers full_fan_speed_layer
    fan_cooling_layer_time slow_down_for_layer_cooling slow_down_layer_time slow_down_min_speed reduce_fan_stop_start_freq
    additional_cooling_fan_speed""".split()
# The same limits as GcodeCheck: nozzle low, nozzle high, bed.
LIMITS = {"PLA": (180, 240, 70), "PETG": (210, 260, 90)}


def brands(profiles, materials):
    """Orca's own PLA and PETG presets for this printer, as differences from the reviewed profile."""
    library = {}
    for vendor, suffix in (("OrcaFilamentLibrary", " @System"), ("Flashforge", " @FF C5")):
        presets = {}
        for path in (profiles / vendor / "filament").rglob("*.json"):
            preset = json.loads(path.read_text(encoding="utf-8-sig"))
            presets[preset["name"]] = preset
        library[vendor] = presets, suffix

    def resolve(name, vendor):
        # Printer presets may build on the shared library, never the other way round.
        preset = library[vendor][0].get(name) or library["OrcaFilamentLibrary"][0][name]
        return (resolve(preset["inherits"], vendor) if preset.get("inherits") else {}) | preset

    found = []
    for vendor, (presets, suffix) in library.items():
        for name, preset in sorted(presets.items()):
            if preset.get("instantiation") != "true" or not name.endswith(suffix):
                continue
            full = resolve(name, vendor)
            family = full["filament_type"][0]
            if family not in LIMITS or name.startswith("Generic "):
                continue
            low, high, bed = LIMITS[family]
            values = {}
            for key in BRAND_KEYS:
                value = full.get(key)
                if isinstance(value, list):
                    value = value[0]
                if value is None or value == "nil":
                    continue
                if not re.fullmatch(r"[0-9]{1,5}([.][0-9]{1,6})?%?", value):
                    raise ValueError(f"Unexpected {key} in {name}")
                if value != materials[family].get(key):
                    values[key] = value
            used = materials[family] | values
            heat = [float(used[k]) for k in ("nozzle_temperature", "nozzle_temperature_initial_layer")]
            plate = [float(used[k]) for k in BRAND_KEYS if k.startswith(("hot_plate", "textured_plate"))]
            if any(not low <= t <= high for t in heat) or any(not 0 < t <= bed for t in plate):
                continue
            title = name.removesuffix(suffix)
            found.append(dict(name=title, vendor=full["filament_vendor"][0], family=family, values=values))
    if len({f["name"] for f in found}) != len(found):
        raise ValueError("Duplicate brand preset")
    return found


def pack(root, profiles=None):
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
    target = dict(base=base, materials=materials)
    if profiles:
        target["brands"] = brands(profiles, materials)
    text = json.dumps(target, ensure_ascii=False, separators=(",", ":"))
    if re.search(r"https?://|(?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z]:[\\/]", text):
        raise ValueError("Private path or address in target")
    return text


if __name__ == "__main__":
    packed = pack(Path(sys.argv[1]), Path(sys.argv[3]) if len(sys.argv) > 3 else None)
    with Path(sys.argv[2]).open("x", encoding="utf8") as dest:
        dest.write(packed)
