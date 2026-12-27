package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FootprintTest {
    /** A flat box made of small triangles, so the outline is followed closely. */
    private fun block(l: Int, b: Int, r: Int, t: Int, height: Float): Placement {
        val data = ByteBuffer.allocateDirect((r - l) * (t - b) * 48 / 25 + 4800).order(ByteOrder.nativeOrder())
        fun point(x: Int, y: Int) { for (v in listOf(x * 64, y * 64, 0, 1)) data.putShort(v.toShort()) }
        for (x in l until r step 5) for (y in b until t step 5) {
            val x1 = minOf(x + 5, r); val y1 = minOf(y + 5, t)
            point(x, y); point(x1, y); point(x1, y1)
            point(x, y); point(x1, y1); point(x, y1)
        }
        data.flip()
        val bounds = Bounds(l.toFloat(), b.toFloat(), r.toFloat(), t.toFloat(), height)
        return Placement(listOf(Mesh(data.slice().order(ByteOrder.nativeOrder()), bounds, setOf(1), 1)), bounds)
    }

    @Test fun findsGapsBetweenModels() {
        val print = Footprint(listOf(block(0, 0, 250, 40, 5f), block(0, 40, 40, 250, 5f)))
        assertFalse(print.clear(30.0, 30.0, 60.0, 60.0))
        assertFalse(print.clear(100.0, 39.5, 110.0, 60.0))
        assertTrue(print.clear(60.0, 60.0, 200.0, 200.0))
    }

    private val target = JsonParser.parseString("""{"base":{"printer_settings_id":"Flashforge Creator 5 0.4",
        "gcode_flavor":"klipper","nozzle_diameter":["0.4","0.4","0.4","0.4"],"prime_tower_width":"28","prime_volume":"40",
        "layer_height":"0.2","initial_layer_print_height":"0.2","wipe_tower_wall_type":"cone","wipe_tower_cone_angle":"12",
        "prime_tower_brim_width":"5","brim_width":"5","brim_type":"no_brim"},
        "materials":{"PLA":{"filament_type":"PLA"}}}""").asJsonObject
    private fun place(vararg objects: Placement): Pair<Double, Double> {
        val project = Project((1..4).map { ColorRow(it, "#112233", "PLA", null) }, false, Layout(),
            listOf(Plate(1, objects.toList(), null)))
        val config = CreatorPlan(project, (1..4).toSet()).configure(target, JsonParser.parseString("{}").asJsonObject, mutableSetOf())
        fun first(key: String) = config[key].asJsonArray[0].asString.toDouble()
        return first("wipe_tower_x") to first("wipe_tower_y")
    }

    @Test fun towerUsesFreeSpaceInsideALayout() {
        // An L-shaped layout fills the bed edges, but leaves a corner that one big rectangle would hide.
        val (x, y) = place(block(5, 5, 250, 60, 150f), block(5, 60, 60, 250, 150f))
        assertTrue("$x $y", x > 72 && y > 72 && x + 28 < 249 && y + 26 < 249)
    }

    /** At thin layers the usual tower is too deep for this strip, and a wider one fits. */
    @Test fun thinLayersCanUseAWiderTower() {
        val project = Project((1..4).map { ColorRow(it, "#112233", "PLA", null) }, false, Layout(),
            listOf(Plate(1, listOf(block(5, 80, 250, 250, 50f)), null)))
        val thin = target.deepCopy().apply { getAsJsonObject("base").addProperty("layer_height", "0.08") }
        val notes = mutableSetOf<String>()
        val config = CreatorPlan(project, (1..4).toSet()).configure(thin, JsonParser.parseString("{}").asJsonObject, notes)
        val width = config["prime_tower_width"].asDouble
        assertTrue("$width", width > 28 && width <= 60)
        assertTrue(notes.any { "wider" in it })
        assertTrue("prime_tower_width" in config["different_settings_to_system"].asJsonArray[0].asString)
        val usual = CreatorPlan(project, (1..4).toSet()).configure(target, JsonParser.parseString("{}").asJsonObject, mutableSetOf())
        assertEquals("28", usual["prime_tower_width"].asString)
    }

    @Test fun fullPlateIsRefused() {
        val error = assertThrows(IllegalArgumentException::class.java) { place(block(5, 5, 250, 250, 50f)) }
        assertTrue(error.message!!.contains("prime tower"))
    }
}
