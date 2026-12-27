package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CreatorPlanTest {
    private fun routes(vararg pairs: Pair<Int,Int>) = ToolChoice(pairs.toMap(),pairs.associate { it.second to it.first })
    private fun solids(n: Int) = (1..n).map { ColorRow(it, "#112233", "PLA", null) }
    private fun ramp() = Project(solids(5) + ColorRow(6,"#112233","PLA",
        Recipe(listOf(2,4), listOf(.4,.6), Gradient(listOf(.9,.1),"0,0.9|1,0.1",true))), true)
    private val target = JsonParser.parseString("""{
        "base":{"printer_settings_id":"Flashforge Creator 5 0.4","gcode_flavor":"klipper",
            "nozzle_diameter":["0.4","0.4","0.4","0.4"],"machine_start_gcode":"LOCAL",
            "change_filament_gcode":"","machine_max_speed_x":["400"]},
        "materials":{"PLA":{"filament_type":"PLA","nozzle_temperature":"215"},
            "PETG":{"filament_type":"PETG","nozzle_temperature":"235"}}
        }""").asJsonObject

    @Test fun physicalCount() {
        for (n in 1..4) {
            val plan = CreatorPlan(Project(solids(n),false),(1..n).toSet())
            assertEquals((1..n).toList(),plan.tools)
        }
        assertThrows(IllegalArgumentException::class.java) {
            CreatorPlan(Project(solids(5),false),(1..5).toSet())
        }
    }

    @Test fun usesRecipeDependenciesAndRemapsPaint() {
        val plan = CreatorPlan(ramp(),setOf(3,5,6))
        assertEquals(listOf(2,3,4,5),plan.physical.map { it.id })
        assertEquals(5,plan.id(6))
        assertEquals("2C",plan.paint("3C"))
        assertEquals("42C1",plan.paint("83C1"))
        assertEquals("0",plan.paint("0"))
        assertThrows(IllegalArgumentException::class.java) { plan.id(1) }
    }

    @Test fun skippedToolsGetUnusedRows() {
        val plan = CreatorPlan(Project(solids(2),false),setOf(1,2),routes(1 to 4,2 to 2))
        assertEquals(listOf(0,2,0,1),plan.rows.map { it.id })
        assertEquals(listOf(1,2,3,4),plan.tools)
        assertEquals(4,plan.id(1))
        assertEquals("1C",plan.paint("4"))
        val result = plan.configure(target,JsonParser.parseString("{}").asJsonObject,mutableSetOf())
        assertEquals(4,result["filament_colour"].asJsonArray.size())
        assertEquals(listOf("1","2","3","4"),result["filament_map"].asJsonArray.map { it.asString })
        assertEquals(2,plan.physical.size)
    }

    @Test fun routeSwapMovesRowsWithPaintAndRecipe() {
        val plan = CreatorPlan(ramp(),setOf(6,3,5),routes(2 to 4,3 to 2,4 to 3,5 to 1))
        val raw = JsonParser.parseString("""{"support_filament":"4","machine_start_gcode":"SOURCE",
            "change_filament_gcode":"SOURCE","machine_max_speed_x":["999"],"nozzle_temperature":["900"],
            "post_process":["SOURCE"],"wall_loops":"3","sparse_infill_pattern":"zig-zag"}""").asJsonObject
        val result = plan.configure(target,raw,mutableSetOf())
        assertEquals(listOf(5,3,4,2,6),plan.rows.map { it.id })
        assertEquals(listOf(1,2,3,4,4),plan.tools)
        assertEquals("2C",plan.paint("3C"))
        assertEquals("1C",plan.paint("8"))
        assertEquals("4,3",result["filament_mixed_components"].asJsonArray[4].asString)
        assertEquals("0.4,0.6",result["filament_mixed_sublayer_ratios"].asJsonArray[4].asString)
        assertEquals("0,0.9|1,0.1",result["filament_mixed_gradient_curve"].asJsonArray[4].asString)
        assertEquals("1",result["filament_mixed_gradient_per_part"].asJsonArray[4].asString)
        assertEquals("0.9,0.1",result["filament_mixed_gradient_range"].asJsonArray[4].asString)
        assertEquals("3",result["support_filament"].asString) // source 4 on tool 3
        assertEquals("OpenCreator PLA (project)",result["filament_settings_id"].asJsonArray[0].asString)
        assertFalse("filament_mixed_components" in result["different_settings_to_system"].asJsonArray[1].asString)
        assertTrue("filament_mixed_components" in result["different_settings_to_system"].asJsonArray[5].asString)
        assertEquals("3",result["wall_loops"].asString)
        assertEquals("rectilinear",result["sparse_infill_pattern"].asString)
        assertEquals("LOCAL",result["machine_start_gcode"].asString)
        assertEquals("",result["change_filament_gcode"].asString)
        assertEquals("400",result["machine_max_speed_x"].asJsonArray[0].asString)
        assertEquals("215",result["nozzle_temperature"].asJsonArray[0].asString)
        assertFalse(result.toString().contains("SOURCE"))
    }

    @Test fun rejectsBadRoutesAndMissingRows() {
        for (bad in listOf(arrayOf(2 to 1),arrayOf(2 to 5,4 to 4),arrayOf(2 to 1,4 to 2,5 to 3))) {
            assertThrows(IllegalArgumentException::class.java) { CreatorPlan(ramp(),setOf(6),routes(*bad)) }
        }
        val plan = CreatorPlan(ramp(),setOf(6))
        for (bad in listOf("C","1","FC","04","4","FFFC")) {
            assertThrows(IllegalArgumentException::class.java) { plan.paint(bad) }
        }
    }

    @Test fun extendedPaintIdsAndLimit() {
        fun palette(n: Int) = Project(solids(2) + (3..n).map {
            ColorRow(it,"#887766","PLA",Recipe(listOf(1,2),listOf(.5,.5),null))
        },false)
        val plan = CreatorPlan(palette(32),setOf(32))
        assertEquals("EFC",plan.paint("EFC"))
        assertEquals("0FC",plan.paint("0FC"))
        assertThrows(IllegalArgumentException::class.java) { CreatorPlan(palette(33),setOf(33)) }
    }

    @Test fun petgUsesLocalValuesAndRejectsExpressions() {
        val p = Project(solids(1).map { it.copy(material="PETG") }, false)
        val plan = CreatorPlan(p,setOf(1))
        assertEquals("235",plan.configure(target,JsonParser.parseString("{}").asJsonObject,
            mutableSetOf())["nozzle_temperature"].asJsonArray[0].asString)
        for (raw in listOf("0.16\nG28","{command}","-1","9999","NaN")) {
            assertNull(ProcessRules.value("layer_height",raw,plan))
        }
    }

    @Test fun sharedToolsMergePaintRecipesAndReferences() {
        val p = Project(listOf("#FF0000","#EE0000","#00FF00","#0000FF","#FFFFFF","#0000EE").mapIndexed { i, hex ->
            ColorRow(i+1,hex,"PLA",null) } +
            ColorRow(7,"#880000","PLA",Recipe(listOf(1,2),listOf(.5,.5),null)) +
            ColorRow(8,"#888888","PLA",Recipe(listOf(1,2,3),listOf(.2,.3,.5),null)) +
            ColorRow(9,"#777777","PLA",Recipe(listOf(4,6),listOf(.5,.5),Gradient(listOf(.9,.1),"",false))),true)
        val limit = assertThrows(ToolLimit::class.java) { CreatorPlan(p,(1..9).toSet()) }
        assertEquals((1..6).toList(),limit.colors.map { it.id })
        val choice = ToolChoice(mapOf(1 to 1,2 to 1,3 to 2,4 to 3,5 to 4,6 to 3),mapOf(1 to 1,2 to 3,3 to 4,4 to 5))
        val plan = CreatorPlan(p,(1..9).toSet(),choice)
        assertEquals(listOf(1,3,4,5,8),plan.rows.map { it.id })
        assertEquals(listOf(1,1,2,3,4,3,1,5,3),(1..9).map(plan::id))
        assertEquals(plan.paint("4"),plan.paint("8"))
        assertEquals(plan.paint("4"),plan.paint("4C"))
        val result = plan.configure(target,JsonParser.parseString("""{"support_filament":"6"}""").asJsonObject,mutableSetOf())
        assertEquals("3",result["support_filament"].asString)
        assertEquals("1,2",result["filament_mixed_components"].asJsonArray[4].asString)
        assertEquals("0.5,0.5",result["filament_mixed_sublayer_ratios"].asJsonArray[4].asString)
        assertEquals(listOf("#FF0000","#00FF00","#0000FF","#FFFFFF"),
            result["filament_colour"].asJsonArray.take(4).map { it.asString })
        val petg = p.copy(rows = p.rows.map { if (it.id == 2) it.copy(material="PETG") else it })
        assertThrows(IllegalArgumentException::class.java) { CreatorPlan(petg,(1..9).toSet(),choice) }
    }
}
