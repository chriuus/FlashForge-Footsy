"""Read trusted Orca relative-E test output. Compare extrusion paths, never execute G-code."""
from collections import Counter, defaultdict
from math import hypot
from pathlib import Path
from statistics import median
import argparse
import json
import re
import sys
import zipfile

FIELDS = set("""filament_colour filament_type filament_map filament_is_mixed filament_mixed_components
filament_mixed_sublayer_ratios filament_mixed_gradient filament_mixed_gradient_range
filament_mixed_gradient_curve filament_mixed_gradient_per_part enable_mixed_color_sublayer
layer_height nozzle_temperature nozzle_temperature_initial_layer gcode_label_objects exclude_object
enable_arc_fitting use_relative_e_distances gcode_skip_config_block""".split())
AXES = re.compile(rb"([XYZE])(-?\d*\.?\d+)")
WALLS = {b"Outer wall", b"Overhang wall"}


def verify_recipes(fixture, output):
    """Compare converted JSON rows with the emitted config, including empty slots."""
    with zipfile.ZipFile(fixture) as archive:
        entry = archive.getinfo("Metadata/project_settings.config")
        if entry.file_size > 2 << 20:
            raise ValueError("Settings too large")
        project = json.loads(archive.read(entry))
    with Path(output).open("rb") as stream:
        stream.seek(max(0, Path(output).stat().st_size - 524288))
        tail = stream.read().decode(errors="replace")
    _, start, tail = tail.partition("; CONFIG_BLOCK_START")
    block, end, _ = tail.partition("; CONFIG_BLOCK_END")
    if not start or not end:
        raise ValueError("Missing Orca configuration")
    settings = {}
    for line in block.splitlines():
        key, _, value = line[2:].partition(" = ")
        if key in FIELDS:
            if key in settings:
                raise ValueError("Ambiguous setting " + key)
            settings[key] = value.strip()
    string_lists = {"filament_colour", "filament_type", "filament_mixed_components",
                    "filament_mixed_sublayer_ratios", "filament_mixed_gradient_range",
                    "filament_mixed_gradient_curve"}
    keys = {"filament_map", "filament_colour", "filament_type", "nozzle_temperature",
            "nozzle_temperature_initial_layer"}
    if "filament_is_mixed" in project:
        keys.update(k for k in FIELDS if "mixed" in k)
    for key in sorted(keys):
        value = project[key]
        # Orca quotes a single empty string row. Multiple empty rows use separators.
        if key in string_lists and value == [""] and settings.get(key) == '""':
            continue
        if isinstance(value, list):
            value = (";" if key in string_lists else ",").join(value)
        if settings.get(key) != value:
            raise ValueError("Fixture and output disagree on " + key)


def scan(path, render=None):
    changes, layers, reports = [], [], []
    settings, surface, volumes = {}, defaultdict(float), Counter()
    heights = defaultdict(lambda: defaultdict(list))
    tool, role = 0, b""
    base = height = x = y = 0.
    tower = None
    commands = []
    relative = False
    with Path(path).open("rb") as stream:
        for line in stream:
            if line.startswith(b";Z:"):
                layers.append(float(line[3:]))
                base = 0.
            elif line.startswith(b";HEIGHT:"):
                height = float(line[8:])
                if base == 0:
                    base = height
            elif line.startswith(b";TYPE:"):
                role = line[6:].strip()
            elif line.startswith(b"; CONFIG_BLOCK_START"):
                for item in stream:
                    if item.startswith(b"; CONFIG_BLOCK_END"):
                        break
                    key, _, value = item[2:].decode(errors="replace").strip().partition(" = ")
                    if key in FIELDS:
                        settings[key] = value
                else:
                    raise ValueError("Missing end of configuration")
                break
            elif line.startswith(b"T") and line[1:2].isdigit():
                tool = int(line[1:].split()[0])
                if tool not in range(4):
                    raise ValueError("Virtual tool in G-code")
                changes.append((len(layers), tool))
            elif line.startswith(b"SET_PRINT_STATS_INFO CURRENT_LAYER="):
                reports.append(int(line.split(b"=")[1]))
            elif line.startswith((b"M82", b"M83", b"M104 ", b"M109 ", b"M140 ", b"M190 ", b"M191 ",
                                  b"G28", b";start_gcode", b";end_gcode", b"SET_PRINT_STATS_INFO TOTAL_LAYER=")):
                commands.append(line.partition(b";")[0].strip().decode() or line.strip().decode())
                if line.startswith(b"M82"):
                    raise ValueError("Absolute E unsupported")
                if line.startswith(b"M83"):
                    relative = True
            elif line.startswith((b"G2 ", b"G3 ")):
                raise ValueError("Arc not supported")
            elif line.startswith((b"G1 ", b"G0 ")):
                if b"X" not in line and b"Y" not in line:
                    continue
                coords = dict(AXES.findall(line.partition(b";")[0]))
                nx, ny = float(coords.get(b"X", x)), float(coords.get(b"Y", y))
                e = float(coords.get(b"E", 0))
                if e > 0 and (nx != x or ny != y):
                    if not relative:
                        raise ValueError("Missing relative extrusion mode")
                    volumes[tool] += e
                    if role == b"Prime tower":
                        if tower is None:
                            tower = [x, y, x, y]
                        tower = [min(tower[0], x, nx), min(tower[1], y, ny),
                                 max(tower[2], x, nx), max(tower[3], y, ny)]
                    elif role in WALLS:
                        if not layers or height <= 0:
                            raise ValueError("No wall layer")
                        if height < base - 0.0005 and tool in (0, 1):
                            heights[len(layers)][tool].append(height)
                        surface[len(layers), tool] += hypot(nx - x, ny - y) * height
                        if render:
                            render(layers[-1], height, tool, x, y, nx, ny)
                x, y = nx, ny
    if not surface or reports != list(range(1, len(layers) + 1)) or not settings:
        raise ValueError("Missing walls, reporting or configuration")
    ratios = {}
    for layer, row in heights.items():
        if row[0] and row[1]:
            a, b = median(row[0]), median(row[1])
            ratios[layer] = a / (a + b)
    return dict(layers=layers, changes=changes, settings=settings, commands=commands, tower=tower,
                lengths=dict(volumes), surface=surface, ratios=ratios)


def compare(a, b, check_ratios=False):
    # Aggregate swept side area by physical tool and nominal layer. This does not prove XY identity.
    delta = sum(abs(a["surface"].get(key, 0) - b["surface"].get(key, 0))
                for key in a["surface"].keys() | b["surface"].keys())
    def without_async_heat(job):
        return [line for line in job["commands"] if not line.startswith("M104 ")]

    def temperatures(job):
        by_tool = defaultdict(list)
        for line in job["commands"]:
            if line.startswith(("M104 ", "M109 ")):
                tool = next((p for p in line.split() if p.startswith("T")), "active")
                by_tool[tool].append(line)
        return by_tool

    result = dict(layers=len(b["layers"]), same_z=a["layers"] == b["layers"],
                  tools=sorted(b["lengths"]), tool_commands=len(b["changes"]),
                  same_tool_sequence=a["changes"] == b["changes"],
                  same_machine_commands=a["commands"] == b["commands"],
                  same_command_counts=Counter(a["commands"]) == Counter(b["commands"]),
                  same_without_m104=without_async_heat(a) == without_async_heat(b),
                  same_heat_order_per_tool=temperatures(a) == temperatures(b),
                  same_tower_bounds=a["tower"] == b["tower"],
                  config_differences=sorted(k for k in FIELDS if a["settings"].get(k) != b["settings"].get(k)),
                  tower_desktop=a["tower"], tower_phone=b["tower"],
                  wall_area_delta_percent=round(100 * delta / sum(a["surface"].values()), 5))
    if check_ratios:
        keys = sorted(b["ratios"])
        if not keys or keys != sorted(a["ratios"]):
            raise ValueError("Different or missing paired sublayers")
        result.update(paired_layers=len(keys), first=b["ratios"][keys[0]], last=b["ratios"][keys[-1]],
                      max_ratio_delta=max(abs(a["ratios"][k] - b["ratios"][k]) for k in keys))
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("desktop")
    parser.add_argument("phone")
    parser.add_argument("--paired", action="store_true", help="two-component T0/T1 test coupon only")
    args = parser.parse_args()
    result = compare(scan(args.desktop), scan(args.phone), args.paired)
    print(json.dumps(result, indent=2))
    return int(not (result["same_z"] and result["same_tool_sequence"] and result["same_machine_commands"]
                    and result["same_tower_bounds"] and not result["config_differences"]
                    and result["wall_area_delta_percent"] < 0.5
                    and result.get("max_ratio_delta", 0) < 0.005))


if __name__ == "__main__":
    sys.exit(main())
