package org.footsy.app

import org.junit.Assert.*
import org.junit.Test

class GcodeCheckTest {
    /** The shape of a two-tool plate as Orca writes it with the Creator 5 profile. */
    private val good = """; HEADER_BLOCK_START
; total layer number: 2
; HEADER_BLOCK_END
; EXECUTABLE_BLOCK_START
EXCLUDE_OBJECT_DEFINE NAME=Model_id_0_copy_0 CENTER=110,110 POLYGON=[[100,100],[120,100],[120,120],[100,100]]
M73 P0 R57
SET_PRINT_STATS_INFO TOTAL_LAYER=2
M140 S55
M191 S0
M106
M106 P3 S0
G90
G21
M83 ; use relative distances for extrusion
T0
M109 S220 T0 ; set nozzle temperature and wait for it to be reached
SET_PRESSURE_ADVANCE ADVANCE=0.025
G1 Z.2 F30000
SET_PRINT_STATS_INFO CURRENT_LAYER=1
SET_VELOCITY_LIMIT ACCEL=500
EXCLUDE_OBJECT_START NAME=Model_id_0_copy_0
G1 E-.8 F1800
G1 X100 Y100 Z.6 F30000
G1 Z.2
G1 E.8 F1800
G1 F3000
G1  X120.000 Y100   E.7000
G1 X120 Y120 E.7
EXCLUDE_OBJECT_END NAME=Model_id_0_copy_0
G1 E-3 F1800
M104 S140 T0
G1 Z.6 F30000
T1
M109 S220 T1
M220 S100
M400
G92 E0
SET_PRINT_STATS_INFO CURRENT_LAYER=2
G1 X100 Y100
G1 Z.4
G1 X120 Y100 E.7 F6000
M73 P100 R0
; EXECUTABLE_BLOCK_END
; filament used [mm] = 14.00, 7.00
; CONFIG_BLOCK_START
; filament_type = PLA;PLA
; first_layer_height = 0.200
; filament_nozzle_map = 0,1
; idle_temperature = 0,0
; gcode_flavor = klipper
; hot_plate_temp = 50,50
; hot_plate_temp_initial_layer = 55,55
; nozzle_temperature = 220,220
; nozzle_temperature_initial_layer = 220,220
; printer_settings_id = Flashforge Creator 5 0.4
; textured_plate_temp = 60,60
; textured_plate_temp_initial_layer = 55,55
; CONFIG_BLOCK_END
"""
    private fun check(text: String, tools: Set<Int> = setOf(0, 1), family: String = "PLA", sublayers: Boolean = false) =
        GcodeCheck.run(text.toByteArray().inputStream(), tools, family, sublayers)

    @Test fun picturesAreTakenOncePerLayer() {
        val first = "SET_PRINT_STATS_INFO CURRENT_LAYER=1\n"; val second = "SET_PRINT_STATS_INFO CURRENT_LAYER=2\n"
        val frame = "TIMELAPSE_TAKE_FRAME\n"
        assertFalse(check(good).timelapse)
        val made = check(good.replace(first, first + frame).replace(second, second + frame))
        assertTrue(made.problems.toString(), made.passed && made.timelapse)
        for (bad in listOf(good.replace(first, frame + first), good.replace(second, second + frame + frame), good.replace(second, second + "TIMELAPSE_TAKE_FRAME HYPERLAPSE=TRUE\n"),
            good.replace("G1 X120 Y120 E.7\n", "G1 X120 Y120 E.7\n$frame"), good.replace(first, first + "TIMELAPSE_RENDER\n"), good.replace(first, first + "_TIMELAPSE_NEW_FRAME\n")))
            assertFalse(bad, check(bad).passed)
    }

    @Test fun outlinesAtTheEdgeOfTheBed() {
        val plain = "POLYGON=[[100,100],[120,100],[120,120],[100,100]]"
        assertTrue(plain in good)
        val edge = check(good.replace(plain, "POLYGON=[[22.6548,21.2132],[43.868,4e-06],[256,-3.81e-06],[22.6548,21.2132]]"))
        assertTrue(edge.problems.toString(), edge.passed)
        for (bad in listOf("[[1e+06,2],[3,4]]", "[[1e06,2],[3,4]]", "[[1,e-06],[3,4]]", "[[1e-06M112,2],[3,4]]", "[[1e-,2],[3,4]]"))
            assertFalse(bad, check(good.replace(plain, "POLYGON=$bad")).passed)
    }

    @Test fun acceptsWhatOrcaWrites() {
        val result = check(good)
        assertEquals(emptyList<String>(), result.problems)
        assertEquals(.6, result.height, 1e-9)
        assertEquals(500.0, result.fastest, 1e-9)
        assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(good.toByteArray()).joinToString("") { "%02x".format(it) }, result.sha)
        assertTrue(check(good.replace("\n", "\r\n")).passed)
        // The text can be split anywhere by the file system.
        val slow = object : java.io.ByteArrayInputStream(good.toByteArray()) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 7))
        }
        assertEquals(result.sha, GcodeCheck.run(slow, setOf(0, 1), "PLA", false).also { assertTrue(it.passed) }.sha)
    }

    @Test fun knowsWherePartsMeetToolChanges() {
        val define = good.lines().first { it.startsWith("EXCLUDE_OBJECT_DEFINE") }
        fun part(n: Int, inside: String = "") = "EXCLUDE_OBJECT_START NAME=P$n\nG1 X${100 + n} Y100 F6000\nG1 X110 Y11$n E.3\n${inside}EXCLUDE_OBJECT_END NAME=P$n\n"
        fun fixed(body: String): Set<String> {
            val text = good.replace(define, (1..3).joinToString("\n") { define.replace("Model_id_0_copy_0", "P$it") })
                .replace(Regex("EXCLUDE_OBJECT_(START|END) NAME=Model_id_0_copy_0\n"), "")
                .replace("G1 X100 Y100\nG1 Z.4\nG1 X120 Y100 E.7 F6000\n", "G1 X100 Y100\nG1 Z.4\nG1 X120 Y100 E.7 F6000\n$body")
            val result = check(text)
            assertEquals(emptyList<String>(), result.problems)
            assertEquals(listOf("P1", "P2", "P3"), result.parts)
            return result.fixed
        }
        val change = "T0\nM109 S220 T0\n"
        assertEquals(emptySet<String>(), fixed(part(1) + part(2) + part(3)))
        assertEquals(setOf("P2"), fixed(part(1) + part(2, change) + part(3)))
        // Right behind a part the nozzle is not where the printer thinks, if that part was skipped.
        assertEquals(setOf("P1"), fixed(part(1) + "G1 Z.8 F600\n" + change + part(2) + part(3)))
        assertEquals(setOf("P1"), fixed(part(1) + "G1 X110 Y111 F600\n" + change + part(2)))
        assertEquals(emptySet<String>(), fixed(part(1) + "G1 X50 F600\n" + change + part(2)))
        assertEquals(setOf("P1", "P2"), fixed(part(1) + "EXCLUDE_OBJECT_START NAME=P2\n" + change + "G1 X101 Y101\nEXCLUDE_OBJECT_END NAME=P2\n"))
        // The same part again is still the same part.
        assertEquals(setOf("P1"), fixed(part(1) + part(1) + change))
        assertEquals(setOf("Model_id_0_copy_0"), check(good).fixed)
    }

    private fun refused(why: String, from: String, to: String) {
        assertTrue(from, good.contains(from))
        val result = check(good.replaceFirst(from, to))
        assertTrue("$to -> ${result.problems}", result.problems.any { it.contains(why) })
    }

    @Test fun refusesCommandsThatAreNotExpected() {
        for (bad in listOf("G28", "G29", "G0 X1", "G2 X100 Y100 I1 J1", "G1", "G1X100", "g1 X100", "G1 X100 X101", "G1 X1e2", "G1 X--5", "G1 XNaN",
            "G1 X100 A5", "G91", "M82", "G92 E5", "G92 X0", "M84", "M112", "M600", "M221 S200", "M220 S400", "M109 S220 T0 T1", "M191 S60",
            "M500", "M206 Z-1", "T4", "T-1", "T0 X", "C5_PRINT_START", "SET_GCODE_OFFSET Z=-1", "SET_KINEMATIC_POSITION Z=50", "SAVE_CONFIG", "RESTART",
            "SET_MAP LANE=extruder0 MAP=T1", "SET_VELOCITY_LIMIT VELOCITY=900", "SET_VELOCITY_LIMIT ACCEL=99999", "SET_VELOCITY_LIMIT ACCEL=0",
            "SET_PRESSURE_ADVANCE ADVANCE=5", "EXCLUDE_OBJECT NAME=Model_id_0_copy_0", "EXCLUDE_OBJECT_START NAME=other", "{G28}", "N5 G28", "M106 S300", "M73 P200"))
            assertFalse(bad, check(good.replaceFirst("M400", bad)).passed)
    }

    @Test fun refusesDangerousMoves() {
        refused("outside the 256 mm bed", "G1 X120 Y120 E.7", "G1 X120 Y256.5 E.7")
        refused("outside the 256 mm bed", "G1 X120 Y120 E.7", "G1 X-.1 Y120 E.7")
        refused("height", "G1 Z.2\n", "G1 Z0\n")
        refused("height", "G1 Z.6 F30000", "G1 Z300 F30000")
        refused("speed", "G1 X120 Y100 E.7 F6000", "G1 X120 Y100 E.7 F60000")
        // Back down to the first layer after the second is printed.
        refused("beside finished layers", "M73 P100 R0", "G1 Z.2\nM73 P100 R0")
        refused("beside finished layers", "M73 P100 R0", "G1 X100 Y110 Z.3 F600\nM73 P100 R0")
        refused("far too much filament", "G1 X120 Y120 E.7", "G1 X120 Y120 E40")
        refused("pushed out", "G1 E.8 F1800", "G1 E20 F1800")
        refused("pulled back", "G1 E-3 F1800", "G1 E-30 F1800")
        refused("before the coordinate mode", "G90\n", "")
        refused("before the coordinate mode", "M83 ; use relative distances for extrusion\n", "")
        refused("before any height", "G1 Z.2 F30000", "G1 X5 E1 F30000")
        // Orca travels to a single-tool model at the height that OpenCreator chose.
        assertTrue(check(good.replaceFirst("G1 Z.2 F30000", "G1 X5 Y5 F30000")).passed)
        // Split layers may step back within their own layer, but never into the one below.
        fun step(z: String) = good.replaceFirst("M73 P100 R0", "G1 X100 Y110 Z$z F600\nM73 P100 R0")
        assertFalse(check(step(".34")).passed)
        assertTrue(check(step(".34"), sublayers = true).passed)
        assertFalse(check(step(".19"), sublayers = true).passed)
    }

    @Test fun refusesWrongHeat() {
        refused("not hot", "M109 S220 T1", "M104 S220 T1") // Printing without waiting.
        refused("not hot", "M109 S220 T1", "M109 S150 T1")
        refused("before it is heated", "M109 S220 T1\n", "")
        refused("limit for PLA is 240", "M109 S220 T1", "M109 S280 T1")
        refused("limit for PLA is 70", "M140 S55", "M140 S110")
        refused("nozzle temperature", "; nozzle_temperature = 220,220", "; nozzle_temperature = 220,320")
        refused("bed temperature", "; textured_plate_temp = 60,60", "; textured_plate_temp = 60,120")
        refused("appears twice", "; gcode_flavor = klipper", "; gcode_flavor = klipper\n; gcode_flavor = klipper")
        refused("not made for", "Flashforge Creator 5 0.4", "Bambu Lab H2D")
        assertFalse(check(good, family = "PETG").passed)
        // Tool 2 waits for the heat of another filament.
        val warm = good.replace("nozzle_temperature = 220,220", "nozzle_temperature = 220,230").replace("initial_layer = 220,220", "initial_layer = 220,230")
        assertTrue(check(warm).problems.toString(), check(warm).problems.any { it.contains("its filament is set to 230") })
        assertTrue(check(warm.replace("M109 S220 T1", "M109 S230 T1")).passed)
    }

    @Test fun aCoolPlateOnlyGetsItsOwnHeat() {
        fun cool(heat: String, first: String = heat, plate: String = "Cool Plate", command: String = heat) = good.replace("M140 S55", "M140 S$command")
            .replace("; hot_plate_temp = ", "; cool_plate_temp = $heat,$heat\n; cool_plate_temp_initial_layer = $first,$first\n; curr_bed_type = $plate\n; hot_plate_temp = ")
        assertEquals(emptyList<String>(), check(cool("40")).problems)
        assertEquals(emptyList<String>(), check(cool("40", "45", command = "45")).problems)
        // On a normal plate these numbers mean nothing.
        assertEquals(emptyList<String>(), check(cool("0", plate = "Textured PEI Plate", command = "55")).problems)
        for (bad in listOf(cool("40", command = "55"), cool("0", command = "40"), cool("20"), cool("40", "75"), cool("40", plate = "Engineering Plate")))
            assertTrue(check(bad).problems.single().contains("plate"))
        assertFalse(check(good.replace("; hot_plate_temp = ", "; curr_bed_type = Cool Plate\n; hot_plate_temp = ")).passed)
    }

    @Test fun refusesWrongToolsAndIncompleteFiles() {
        assertFalse(check(good, setOf(0)).passed)
        assertFalse(check(good, setOf(0, 2)).passed)
        assertFalse(check(good, setOf(0, 1, 2)).passed)
        // Cut anywhere, a file is refused.
        val lines = good.trimEnd().lines()
        for (n in 0 until lines.size) assertFalse("$n lines", check(lines.take(n).joinToString("\n")).passed)
        refused("follows layer", "CURRENT_LAYER=2", "CURRENT_LAYER=3")
        refused("incomplete", "TOTAL_LAYER=2", "TOTAL_LAYER=5")
        refused("outside the print section", "; CONFIG_BLOCK_START", "G28\n; CONFIG_BLOCK_START")
        assertFalse(check(good + "G28\n").passed)
        assertFalse(check("; HEADER\nG28\n$good").passed)
        assertFalse(check("x".repeat(3 shl 20)).passed)
    }

    @Test fun refusesWhatOpenCreatorWouldMisread() {
        refused("used filaments", "14.00, 7.00", "14.00, 0.00")
        refused("used filaments", "; filament used [mm] = 14.00, 7.00\n", "")
        refused("first layer height", "first_layer_height = 0.200", "first_layer_height = 0.300")
        refused("other tools", "filament_nozzle_map = 0,1", "filament_nozzle_map = 1,0")
        refused("waiting temperature", "idle_temperature = 0,0", "idle_temperature = 0,300")
        refused("first nozzle", "nozzle_temperature_initial_layer = 220,220", "nozzle_temperature_initial_layer = 230,220")
        refused("bed temperature", "M140 S55\n", "")
        refused("poop=", "; total layer number: 2", "; total layer number: 2 ; poop=5")
        refused("first tool", "; HEADER_BLOCK_END", "; HEADER_BLOCK_END\n" + "; filler\n".repeat(9000))
        // The settings sit further from the end than OpenCreator looks.
        refused("used filaments", "; CONFIG_BLOCK_END", "; filler = x\n".repeat(6000) + "; CONFIG_BLOCK_END")
    }

    @Test fun aSingleToolMayBeHeatedByOpenCreator() {
        val one = good.replace(Regex("(?s)M104 S140 T0.*?M400\n"), "").replace("T0\nM109 S220 T0 ; set nozzle temperature and wait for it to be reached\n", "").replace("14.00, 7.00", "14.00, 0.00")
        assertEquals(emptyList<String>(), check(one, setOf(0)).problems)
        assertFalse(check(one, setOf(1)).problems.isEmpty() && one.contains("T0"))
        assertFalse(check(one.replace("nozzle_temperature_initial_layer = 220", "nozzle_temperature_initial_layer = 0"), setOf(0)).passed)
    }
}
