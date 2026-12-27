"""Compare two trusted, relative-E cube outputs locally. Never executes G-code."""
from collections import Counter, defaultdict
from pathlib import Path
import re
import sys

KEYS = """printer_settings_id nozzle_diameter printable_area filament_map filament_type
nozzle_temperature nozzle_temperature_initial_layer layer_height machine_start_gcode
machine_end_gcode layer_change_gcode before_layer_change_gcode gcode_label_objects
exclude_object gcode_skip_config_block enable_arc_fitting gcode_flavor use_relative_e_distances
nozzle_temperature_range_high nozzle_temperature_range_low required_nozzle_HRC
temperature_vitrification overhang_fan_speed filament_multitool_ramming
filament_multitool_ramming_volume print_extruder_id nozzle_volume_type flush_volumes_matrix
flush_volumes_vector extruder_printable_height extruder_bed_exclude_volumes""".split()


def read(path):
    fields, layers, commands, moves = {}, [], [], []
    features = Counter()
    extrusions = defaultdict(list)
    feature = ""
    for raw in Path(path).read_text(encoding="utf8").splitlines():
        line = raw.strip()
        if line.startswith("; ") and " = " in line:
            key, value = line[2:].split(" = ", 1)
            if key in KEYS:
                fields[key] = value
        if line.startswith(";Z:"):
            layers.append(float(line[3:]))
        if line.startswith(";TYPE:"):
            feature = line[6:]
        if line in (";start_gcode", ";end_gcode"):
            commands.append(line)
        cmd = line.partition(";")[0].strip()
        if re.match(r"^(?:T\d+|M(?:82|83|104|109|140|190|191)|G28|SET_PRINT_STATS_INFO|C5_\w+|PRINT_\w+)\b", cmd):
            commands.append(cmd)
        if cmd.startswith(("G0 ", "G1 ", "G2 ", "G3 ")):
            moves.append(cmd)
            if " E" in cmd and (" X" in cmd or " Y" in cmd):
                features[len(layers), feature] += 1
                extrusions[len(layers), feature].append(cmd)
    if len(layers) != 125 or not features or not moves:
        raise ValueError("Expected a 125-layer cube with extrusion")
    return fields, layers, commands, moves, features, extrusions


def compare(desktop, mobile):
    a, b = read(desktop), read(mobile)
    diff = [key for key in KEYS if key not in a[0] or a[0][key] != b[0].get(key)]
    print("Configuration mismatches", diff)
    print("Layer heights identical", a[1] == b[1])
    print("Tool, temperature, mode and reporting commands identical", a[2] == b[2])
    print("Moves", len(a[3]), len(b[3]), "identical", a[3] == b[3])
    print("Extrusion counts per feature and layer identical", a[4] == b[4])
    for kind in sorted({kind for _, kind in a[5].keys() | b[5].keys()}):
        keys = [k for k in a[5].keys() | b[5].keys() if k[1] == kind]
        matches = sum(a[5].get(k) == b[5].get(k) for k in keys)
        print(f"{kind} identical extrusion lines on {matches}/{len(keys)} layers")
    return not diff and a[1:] == b[1:]


if __name__ == "__main__":
    sys.exit(0 if compare(*sys.argv[1:]) else 1)
