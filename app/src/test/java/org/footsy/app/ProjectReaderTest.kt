package org.footsy.app

import java.io.ByteArrayOutputStream
import com.google.gson.Gson
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProjectReaderTest {
    @get:Rule val cache = TemporaryFolder()
    private val settings = "Metadata/project_settings.config"
    private val sample = """{"filament_colour":["#113344","#334455","#112244"],
        "filament_is_mixed":["0","0","1"],"filament_mixed_components":["","","1,2"],
        "filament_mixed_sublayer_ratios":["","","0.4,0.6"],"enable_mixed_color_sublayer":"1"}"""

    private fun read(json: String, vararg names: String): Project {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { out ->
            for (name in names.toList().ifEmpty { listOf(settings) }) {
                out.putNextEntry(ZipEntry(name))
                out.write(json.toByteArray())
                out.closeEntry()
            }
        }
        return try {
            ProjectReader.inspect(buffer.toByteArray().inputStream(), cache.root)
        } finally {
            assertTrue(cache.root.listFiles()!!.isEmpty())
        }
    }

    @Test fun single() {
        assertEquals(1, read("""{"filament_colour":["#126789"]}""").physical.size)
    }

    @Test fun physicalAndVirtual() {
        val p = read(sample)
        assertEquals(2, p.physical.size)
        assertEquals(listOf(0.4, 0.6), p.mixes.single().recipe!!.ratios)
        assertTrue(p.sublayers)
    }

    /** Bambu Studio 2.7 and later. */
    @Test fun oneValueForEveryFilament() {
        val p = read("""{"filament_colour":["#F2910B","#A7A6A8"],"filament_type":["PLA","PLA"],"filament_is_mixed":["0"],"filament_mixed_components":[""]}""")
        assertEquals(2, p.physical.size)
        assertEquals(listOf("PLA", "PLA"), p.rows.map { it.material })
        // Not a way around the checks on mixes, and other lengths are still an error.
        assertThrows(IllegalArgumentException::class.java) { read("""{"filament_colour":["#F2910B","#A7A6A8"],"filament_is_mixed":["1"],"filament_mixed_components":["1,2"],"filament_mixed_sublayer_ratios":["0.5,0.5"]}""") }
        assertThrows(IllegalArgumentException::class.java) { read("""{"filament_colour":["#F2910B","#A7A6A8","#000000"],"filament_is_mixed":["0","0"]}""") }
    }

    @Test fun malformed() {
        for (bad in listOf("1,1", "1,3", "1,4", "0,2")) {
            assertThrows(IllegalArgumentException::class.java) { read(sample.replace("1,2", bad)) }
        }
        assertThrows(IllegalArgumentException::class.java) { read(sample.replace("0.6", "0.2")) }
        assertThrows(IllegalArgumentException::class.java) { read(sample.replace("1,2", "")) }
    }

    @Test fun archiveBoundaries() {
        assertThrows(IllegalArgumentException::class.java) { read(sample, settings, settings.lowercase()) }
        assertThrows(NoSuchElementException::class.java) { read(sample, "../$settings") }
        assertThrows(IllegalArgumentException::class.java) { read(" ".repeat(2097153)) }
    }

    // Generate the metadata in memory so the suite needs no external models.
    private fun project(physical: Int, mixed: Int, gradients: Int): Project {
        val total = physical + mixed
        fun rows(default: String, value: String, count: Int = mixed) =
            List(total) { if (it >= total - count) value else default }
        return read(Gson().toJson(mapOf(
            "filament_colour" to List(total) { "#%06X".format(it * 41599) },
            "filament_is_mixed" to rows("0", "1"),
            "filament_mixed_components" to rows("", "2,4"),
            "filament_mixed_sublayer_ratios" to rows("", "0.4,0.6"),
            "filament_mixed_gradient" to rows("0", "1", gradients),
            "filament_mixed_gradient_range" to rows("", "0.9,0.1", gradients),
            "filament_mixed_gradient_curve" to rows("", "0,0.9|0.5,0.4|1,0.1", gradients),
            "filament_mixed_gradient_per_part" to rows("0", "1", minOf(gradients, 1)),
            "enable_mixed_color_sublayer" to true
        )))
    }

    @Test fun perPartGradient() {
        val p = project(physical = 5, mixed = 3, gradients = 2)
        assertEquals(5, p.physical.size)
        assertEquals(3, p.mixes.size)
        assertEquals(2, p.gradients)
        assertEquals(listOf(2,4), p.mixes.first().recipe!!.ids)
        val ramp = p.rows.last().recipe!!.gradient!!
        assertEquals(listOf(0.9, 0.1), ramp.range)
        assertTrue(ramp.perPart && ramp.curve.isNotEmpty() && p.sublayers)
    }

    @Test fun manyMixes() {
        val p = project(physical = 4, mixed = 28, gradients = 0)
        assertEquals(4, p.physical.size)
        assertEquals(28, p.mixes.size)
        assertEquals(0, p.gradients)
        assertTrue(p.sublayers)
    }
}
