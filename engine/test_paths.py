"""Run via python -B -m unittest discover -s engine. No printer or 3MF downloads."""
import io
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from paths import compare, scan, verify_recipes

PLATE = """M83
;Z:0.2
;HEIGHT:0.2
SET_PRINT_STATS_INFO CURRENT_LAYER=1
M104 S220 T0
M104 S210 T1
T0
;TYPE:Outer wall
;HEIGHT:0.08
G1 X1 E0.1
T1
;HEIGHT:0.12
G1 X2 E0.1
;TYPE:Prime tower
G1 X3 Y1 E0.1
; CONFIG_BLOCK_START
; filament_map = 1,2,1
; filament_is_mixed = 0,0,1
; filament_mixed_gradient = 0,0,1
; filament_mixed_gradient_per_part = 0,0,1
; filament_mixed_gradient_range = ;;0.9,0.1
; filament_mixed_gradient_curve = ;;0,0.9|1,0.1
; filament_mixed_components = ;;1,2
; filament_mixed_sublayer_ratios = ;;0.4,0.6
; enable_mixed_color_sublayer = 1
; filament_colour = #000000;#FFFFFF;#999999
; filament_type = PLA;PLA;PLA
; nozzle_temperature = 220,210,220
; nozzle_temperature_initial_layer = 220,210,220
; CONFIG_BLOCK_END
"""


class PathTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.file = Path(temp.name) / "test.gcode"
        self.file.write_text(PLATE)
        self.base = scan(self.file)

    def test_sublayers(self):
        self.assertAlmostEqual(self.base["ratios"][1], .4)
        self.assertEqual(self.base["tower"], [2, 0, 3, 1])
        self.assertEqual(self.base["changes"], [(1, 0), (1, 1)])
        self.assertEqual(compare(self.base, self.base, True)["max_ratio_delta"], 0)

    def test_reject_invalid_sequences(self):
        for bad in (PLATE.replace("\nT1", "\nT4"), PLATE.replace("M83", "M82"),
                    PLATE.replace("CURRENT_LAYER=1", "CURRENT_LAYER=2"),
                    PLATE.replace("CONFIG_BLOCK_END", "incomplete")):
            self.file.write_text(bad)
            with self.assertRaises(ValueError):
                scan(self.file)

    def test_heating_order(self):
        self.file.write_text(PLATE.replace("M104 S220 T0\nM104 S210 T1", "M104 S210 T1\nM104 S220 T0"))
        result = compare(self.base, scan(self.file))
        self.assertFalse(result["same_machine_commands"])
        self.assertTrue(result["same_heat_order_per_tool"])
        self.assertTrue(result["same_command_counts"])

    def test_one_empty_recipe_row(self):
        settings = {k: [""] if ";" in v else [v.split(",")[0]]
                    for k, v in self.base["settings"].items()}
        settings.update(filament_colour=["#000000"], filament_type=["PLA"],
                        enable_mixed_color_sublayer="0")
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("Metadata/project_settings.config", json.dumps(settings))
        block = ["; CONFIG_BLOCK_START"]
        for key, value in settings.items():
            field = value if isinstance(value, str) else value[0] or '""'
            block.append(f"; {key} = {field}")
        block.append("; CONFIG_BLOCK_END")
        self.file.write_text("\n".join(block))
        verify_recipes(archive, self.file)
        self.file.write_text("\n".join(block).replace('""', '1,2'))
        with self.assertRaises(ValueError):
            verify_recipes(archive, self.file)

    def test_edited_curve(self):
        project = dict(filament_map=["1", "2", "1"], filament_colour=["#000000", "#FFFFFF", "#999999"],
                       filament_type=["PLA"]*3, nozzle_temperature=["220", "210", "220"],
                       nozzle_temperature_initial_layer=["220", "210", "220"], enable_mixed_color_sublayer="1",
                       filament_is_mixed=["0", "0", "1"], filament_mixed_gradient=["0", "0", "1"],
                       filament_mixed_gradient_per_part=["0", "0", "1"],
                       filament_mixed_gradient_range=["", "", "0.9,0.1"],
                       filament_mixed_gradient_curve=["", "", "0,0.9|1,0.1"],
                       filament_mixed_components=["", "", "1,2"],
                       filament_mixed_sublayer_ratios=["", "", "0.4,0.6"])
        archive = io.BytesIO()
        with zipfile.ZipFile(archive, "w") as z:
            z.writestr("Metadata/project_settings.config", json.dumps(project))
        verify_recipes(archive, self.file)
        self.file.write_text(PLATE.replace("0,0.9|1,0.1", "0,0.1|1,0.9"))
        with self.assertRaisesRegex(ValueError, "gradient_curve"):
            verify_recipes(archive, self.file)
