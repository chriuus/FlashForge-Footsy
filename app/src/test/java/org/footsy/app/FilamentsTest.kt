package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class FilamentsTest {
    private val target = JsonParser.parseString("""{
        "base":{"printer_settings_id":"Flashforge Creator 5 0.4","gcode_flavor":"klipper","nozzle_diameter":["0.4","0.4","0.4","0.4"]},
        "materials":{"PLA":{"filament_type":"PLA","filament_vendor":"Generic","filament_flow_ratio":"0.98","nozzle_temperature":"220","filament_start_gcode":"OWN"}},
        "brands":[
            {"name":"SUNLU PLA+ 2.0","vendor":"SUNLU","family":"PLA","values":{"filament_flow_ratio":"1.0"}},
            {"name":"SUNLU PLA+","vendor":"SUNLU","family":"PLA","values":{"filament_flow_ratio":"1.0"}},
            {"name":"SUNLU Silk PLA+","vendor":"SUNLU","family":"PLA","values":{"nozzle_temperature":"230"}},
            {"name":"SUNLU PETG","vendor":"SUNLU","family":"PETG","values":{}},
            {"name":"Acme PLA+","vendor":"Acme","family":"PLA","values":{}}]}""").asJsonObject
    private val filaments = Filaments(target)
    private fun name(material: String, brand: String, family: String = "PLA", profile: String? = null) =
        filaments.of(Spool("#112233", material, brand, profile), family)?.name

    @Test fun matchesBrandAndExactType() {
        assertEquals("SUNLU PLA+", name("PLA+", "SUNLU"))
        assertEquals("SUNLU PLA+", name("pla+", "Sunlu"))
        assertEquals("SUNLU PLA+ 2.0", name("PLA+ 2.0", "SUNLU"))
        assertEquals("SUNLU Silk PLA+", name("PLA+ Silk", "SUNLU"))
        assertEquals("SUNLU PETG", name("PETG", "SUNLU", "PETG"))
        // No guessing: a plain or unknown type stays generic.
        for ((m, b) in listOf("PLA" to "SUNLU", "PLA+" to "", "" to "SUNLU", "PLA+" to "Other", "PETG" to "SUNLU")) assertNull("$b $m", name(m, b))
    }

    @Test fun aChoiceByHandWins() {
        assertEquals("SUNLU PLA+ 2.0", name("PLA+", "SUNLU", profile = "SUNLU PLA+ 2.0"))
        assertNull(name("PLA+", "SUNLU", profile = ""))
        assertNull(name("PLA+", "SUNLU", profile = "SUNLU PETG"))
        assertNull(name("PLA+", "SUNLU", profile = "gone"))
        assertEquals(listOf("Acme PLA+", "SUNLU PLA+"), filaments.offer(Spool(null, "PLA+", "Acme"), "PLA").take(2).map { it.name })
        assertTrue(Filaments(JsonParser.parseString("{}").asJsonObject).all.isEmpty())
    }

    @Test fun everyToolKeepsItsOwnSettings() {
        val project = Project((1..3).map { ColorRow(it, "#112233", "PLA", null) }, false)
        val choice = ToolChoice(mapOf(1 to "#000000", 2 to "#FFFF00", 3 to "#00FFFF"),
            mapOf(1 to Blend.of(1), 2 to Blend.of(2), 3 to Blend(mapOf(2 to 1, 3 to 1))))
        val plan = CreatorPlan(project, setOf(1, 2, 3), choice, null,
            mapOf(2 to filaments.named("SUNLU PLA+")!!, 3 to filaments.named("SUNLU Silk PLA+")!!))
        val c = plan.configure(target, JsonParser.parseString("{}").asJsonObject, mutableSetOf())
        fun list(key: String) = c[key].asJsonArray.map { it.asString }
        assertEquals(listOf("0.98", "1.0", "0.98", "1.0"), list("filament_flow_ratio"))
        assertEquals(listOf("220", "220", "230", "220"), list("nozzle_temperature"))
        assertEquals(listOf("Generic", "SUNLU", "SUNLU", "SUNLU"), list("filament_vendor"))
        assertEquals("OpenCreator SUNLU PLA+ (project)", list("filament_settings_id")[1])
        assertEquals(List(4) { "OWN" }, list("filament_start_gcode"))
        assertEquals(List(4) { "15" }, list("filament_printable"))
        assertEquals(listOf("1", "2", "3", "4"), list("filament_self_index"))
        // A profile that carries anything unreviewed is refused.
        val bad = Filaments.Profile("x", "x", "PLA", mapOf("post_process" to "1"))
        assertThrows(IllegalArgumentException::class.java) { CreatorPlan(project, setOf(1, 2, 3), choice, null, mapOf(1 to bad))
            .configure(target, JsonParser.parseString("{}").asJsonObject, mutableSetOf()) }
    }
}
