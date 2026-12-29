"""Build Footsy's printer profile from OrcaSlicer's own files and the changes in profile.json.

python3 -B engine/make_profile.py ORCA_CHECKOUT app/src/main/assets/creator-target.json
Use the OrcaSlicer revision that the engine is built from. See docs/dev/PROFILE.md.
"""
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
# The same limits as Limits.kt: nozzle low, nozzle high, bed.
LIMITS = {"PLA": (180, 240, 70), "PETG": (210, 260, 90)}
# What a preset file says about itself, not about printing.
ABOUT = """type name from instantiation inherits renamed_from setting_id filament_id bed_type compatible_printers default_print_profile
    default_filament_profile post_process bbl_use_printhost bed_custom_model bed_custom_texture printer_notes
    printhost_authorization_type printhost_ssl_ignore_revoke wall_infill_order""".split()


def library(profiles, vendor, *kinds):
    presets = {}
    for kind in kinds:
        for path in (profiles / vendor / kind).rglob("*.json"):
            preset = json.loads(path.read_text(encoding="utf-8-sig"))
            presets[preset["name"]] = preset
    return presets


def resolve(name, own, shared):
    # Printer presets may build on the shared library, never the other way round.
    preset = own.get(name) or shared[name]
    return (resolve(preset["inherits"], own, shared) if preset.get("inherits") else {}) | preset


def one(value):
    """A filament setting as the single value that all its columns share."""
    if isinstance(value, list):
        if len(set(value)) != 1:
            raise ValueError("Expected the same value for every extruder")
        value = value[0]
    return value


def brands(shared, own, materials):
    """Orca's own PLA and PETG presets for this printer, as differences from the reviewed profile."""
    found = []
    for presets, suffix in ((shared, " @System"), (own, " @FF C5")):
        for name, preset in sorted(presets.items()):
            if preset.get("instantiation") != "true" or not name.endswith(suffix):
                continue
            full = resolve(name, presets, shared)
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
            found.append(dict(name=name.removesuffix(suffix), vendor=full["filament_vendor"][0], family=family, values=values))
    if len({f["name"] for f in found}) != len(found):
        raise ValueError("Duplicate brand preset")
    return found


def build(orca, changes):
    profiles = orca / "resources" / "profiles"
    own = library(profiles, "Flashforge", "machine", "process")
    base = resolve(changes["process"], own, {}) | resolve(changes["machine"], own, {})
    base = {k: v for k, v in base.items() if k not in ABOUT}
    base |= {k: base[k] if isinstance(base[k], list) else [base[k]] for k in changes["lists"]} | changes["base"]
    if base["nozzle_diameter"] != ["0.4"] * 4:
        raise ValueError("Unreviewed machine")
    shared = library(profiles, "OrcaFilamentLibrary", "filament")
    filaments = library(profiles, "Flashforge", "filament")
    materials = {}
    for family, change in changes["materials"].items():
        preset = resolve(change["preset"], filaments, shared)
        if preset["filament_type"][0] != family:
            raise ValueError("Unexpected material")
        materials[family] = {k: one(v) for k, v in preset.items() if k not in ABOUT} | change["values"]
    for settings in [base, *materials.values()]:
        if any(re.search(r"token|api_key|password|serial|authorization|device_id|post_process|plugin|print_host|url", k, re.I)
               for k in settings):
            raise ValueError("Connection or executable setting in the profile")
    text = json.dumps(dict(base=base, materials=materials, brands=brands(shared, filaments, materials)),
                      ensure_ascii=False, indent=1, sort_keys=True) + "\n"
    if re.search(r"https?://|(?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z]:[\\/]", text):
        raise ValueError("Path or address in the profile")
    return text


if __name__ == "__main__":
    changes = json.loads(Path(__file__).with_name("profile.json").read_text(encoding="utf-8"))
    Path(sys.argv[2]).write_text(build(Path(sys.argv[1]), changes), encoding="utf-8", newline="\n")
