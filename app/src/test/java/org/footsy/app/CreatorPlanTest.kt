package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class CreatorPlanTest {
    private fun routes(vararg pairs: Pair<Int,Int>) = ToolChoice(pairs.associate { it.second to "#112233" },pairs.associate { it.first to Blend.of(it.second) })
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
        assertEquals(listOf(2,3,4,5),plan.colors.map { it.id })
        assertEquals(5,plan.id(6))
        assertEquals("2C",plan.paint("3C"))
        assertEquals("42C1",plan.paint("83C1"))
        assertEquals("0",plan.paint("0"))
        assertThrows(IllegalArgumentException::class.java) { plan.id(1) }
    }

    @Test fun skippedToolsGetUnusedRows() {
        val plan = CreatorPlan(Project(solids(2),false),setOf(1,2),routes(1 to 4,2 to 2))
        assertEquals(listOf("#808080","#112233","#808080","#112233"),plan.rows.map { it.hex })
        assertEquals(listOf(1,2,3,4),plan.tools)
        assertEquals(4,plan.id(1))
        assertEquals("1C",plan.paint("4"))
        val result = plan.configure(target,JsonParser.parseString("{}").asJsonObject,mutableSetOf())
        assertEquals(4,result["filament_colour"].asJsonArray.size())
        assertEquals(listOf("1","2","3","4"),result["filament_map"].asJsonArray.map { it.asString })
        assertEquals(2,plan.physical.size)
    }

    @Test fun brimAndSupportChoicesReplaceTheFile() {
        val source = JsonParser.parseString("""{"enable_support":"1","support_type":"normal(auto)","support_style":"snug","brim_type":"auto_brim","brim_width":"3"}""").asJsonObject
        fun made(extras: Extras) = CreatorPlan(Project(solids(1),false),setOf(1),extras = extras).configure(target,source,mutableSetOf()).let { c ->
            listOf("enable_support","support_type","support_style","brim_type","brim_width").map { c[it].asString } }
        assertEquals(listOf("1","normal(auto)","snug","auto_brim","3"),made(Extras()))
        assertEquals(listOf("1","tree(auto)","default","outer_only","10"),made(Extras(Extras.Brim.WIDE,Extras.Support.TREE)))
        assertEquals(listOf("0","no_brim"),made(Extras(Extras.Brim.NONE,Extras.Support.NONE)).let { listOf(it[0],it[3]) })
        // Every value has to be one that Orca's checked list allows, and nothing else may be dropped from a model.
        for (e in Extras.Brim.entries.map { Extras(it) } + Extras.Support.entries.map { Extras(support = it) }) {
            val plan = CreatorPlan(Project(solids(1),false),setOf(1))
            for ((key, value) in e.settings) { assertEquals(value,ProcessRules.value(key,value,plan)); assertTrue(e.replaces(key)) }
            assertFalse(e.replaces("wall_loops"))
        }
        assertFalse(Extras().replaces("brim_type") || Extras().replaces("enable_support"))
    }

    @Test fun aCoolPlateGetsTheUsersTemperature() {
        fun made(bed: Int?) = CreatorPlan(Project(solids(2),false),setOf(1,2),extras = Extras(bed = bed)).configure(target,JsonParser.parseString("{}").asJsonObject,mutableSetOf())
        val cool = made(40)
        assertEquals("Cool Plate",cool["curr_bed_type"].asString)
        for (key in Extras.COOL) assertEquals(List(cool["filament_colour"].asJsonArray.size()) { "40" },cool[key].asJsonArray.map { it.asString })
        assertEquals(target.getAsJsonObject("base")["curr_bed_type"],made(null)["curr_bed_type"])
        for (wrong in listOf(0,24,71,200)) assertTrue(runCatching { made(wrong) }.isFailure)
    }

    @Test fun strengthChoicesReplaceTheFile() {
        val source = JsonParser.parseString("""{"wall_loops":"3","sparse_infill_density":"25%","sparse_infill_pattern":"crosshatch","fill_multiline":"2"}""").asJsonObject
        fun made(extras: Extras) = CreatorPlan(Project(solids(1),false),setOf(1),extras = extras).configure(target,source,mutableSetOf()).let { c ->
            listOf("wall_loops","sparse_infill_density","sparse_infill_pattern","fill_multiline").map { c[it].asString } }
        assertEquals(listOf("3","25%","crosshatch","2"),made(Extras()))
        assertEquals(listOf("5","25%","crosshatch","2"),made(Extras(walls = 5)))
        assertEquals(listOf("3","40%","gyroid","1"),made(Extras(infill = 40, pattern = Extras.Pattern.GYROID)))
        for (e in Extras.Pattern.entries.map { Extras(pattern = it) } + (0..100).map { Extras(infill = it) } + Extras.WALLS.map { Extras(walls = it) }) {
            val plan = CreatorPlan(Project(solids(1),false),setOf(1))
            for ((key, value) in e.settings) {
                assertEquals(value,ProcessRules.value(key,value,plan))
                // An area that the author made stronger inside a model stays as it is.
                assertTrue(e.replaces(key) && !e.replaces(key,true))
            }
            assertFalse(e.replaces("brim_type") || e.replaces("top_shell_layers"))
        }
        assertFalse(Extras().replaces("wall_loops") || Extras().replaces("sparse_infill_density"))
        assertTrue(runCatching { Extras(infill = 101) }.isFailure && runCatching { Extras(walls = 0) }.isFailure)
    }

    @Test fun routeSwapMovesRowsWithPaintAndRecipe() {
        val plan = CreatorPlan(ramp(),setOf(6,3,5),routes(2 to 4,3 to 2,4 to 3,5 to 1))
        val raw = JsonParser.parseString("""{"support_filament":"4","machine_start_gcode":"SOURCE",
            "change_filament_gcode":"SOURCE","machine_max_speed_x":["999"],"nozzle_temperature":["900"],
            "post_process":["SOURCE"],"wall_loops":"3","sparse_infill_pattern":"zig-zag"}""").asJsonObject
        val result = plan.configure(target,raw,mutableSetOf())
        assertEquals(listOf(4,2,3,1,5),(2..6).map(plan::id))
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

    @Test fun unsafeAuthorChoicesAreReplaced() {
        val plan = CreatorPlan(Project(solids(1),false),setOf(1))
        for (key in listOf("layer_height","initial_layer_print_height")) {
            assertEquals("0.08",ProcessRules.value(key,"0.05",plan))
            assertEquals("0.12",ProcessRules.value(key,"0.12",plan))
        }
        assertNull(ProcessRules.value("print_sequence","by object",plan))
        val notes = mutableSetOf<String>()
        val result = plan.configure(target,JsonParser.parseString("""{"layer_height":"0.06","print_sequence":"by object"}""").asJsonObject,notes)
        assertEquals("0.08",result["layer_height"].asString)
        assertFalse(result.toString().contains("by object"))
        assertTrue(notes.any { it.startsWith("Raised the layer height") } && notes.any { it.startsWith("Prints all models layer by layer") })
    }

    @Test fun sharedToolsMergePaintRecipesAndReferences() {
        val p = Project(listOf("#FF0000","#EE0000","#00FF00","#0000FF","#FFFFFF","#0000EE").mapIndexed { i, hex ->
            ColorRow(i+1,hex,"PLA",null) } +
            ColorRow(7,"#880000","PLA",Recipe(listOf(1,2),listOf(.5,.5),null)) +
            ColorRow(8,"#888888","PLA",Recipe(listOf(1,2,3),listOf(.2,.3,.5),null)) +
            ColorRow(9,"#777777","PLA",Recipe(listOf(4,6),listOf(.5,.5),Gradient(listOf(.9,.1),"",false))),true)
        val limit = assertThrows(ToolLimit::class.java) { CreatorPlan(p,(1..9).toSet()) }
        assertEquals((1..6).toList(),limit.colors.map { it.id })
        val choice = ToolChoice(mapOf(1 to "#FF0000",2 to "#00FF00",3 to "#0000FF",4 to "#FFFFFF"),
            mapOf(1 to 1,2 to 1,3 to 2,4 to 3,5 to 4,6 to 3).mapValues { Blend.of(it.value) })
        val plan = CreatorPlan(p,(1..9).toSet(),choice)
        assertEquals(1,plan.mixes.size)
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

    @Test fun mixedColorsBecomeOrcaRecipes() {
        val hex = listOf("#000000","#FFFF00","#FFFFFF","#6A00D5","#FF0000","#FF8000","#FF8100")
        val p = Project(hex.mapIndexed { i, h -> ColorRow(i+1,h,"PLA",null) } +
            ColorRow(8,"#777777","PLA",Recipe(listOf(6,5),listOf(.5,.5),null)),false)
        val orange = Blend(mapOf(3 to 1,2 to 2))
        val choice = ToolChoice(mapOf(1 to "#000000",2 to "#FFFF00",3 to "#FF0000",4 to "#FFFFFF"),
            mapOf(1 to Blend.of(1),2 to Blend.of(2),3 to Blend.of(4),4 to Blend(mapOf(1 to 1,3 to 1)),
                5 to Blend.of(3),6 to orange,7 to orange),.12)
        val plan = CreatorPlan(p,(1..8).toSet(),choice)
        assertEquals(listOf(1,2,4,5,3,6,6,7),(1..8).map(plan::id))
        val result = plan.configure(target,JsonParser.parseString("""{"layer_height":"0.3","support_filament":"6",
            "top_shell_layers":"4","bottom_shell_layers":"3","outer_wall_filament_id":"6"}""").asJsonObject,mutableSetOf())
        fun row(key: String, i: Int) = result[key].asJsonArray[i-1].asString
        assertEquals("2,3",row("filament_mixed_components",6))
        assertEquals(listOf(2/3.0,1/3.0),row("filament_mixed_sublayer_ratios",6).split(',').map { it.toDouble() })
        // The author's own half and half mix of orange and red, now made of yellow and red.
        assertEquals("3,2",row("filament_mixed_components",7))
        assertEquals(listOf(2/3.0,1/3.0),row("filament_mixed_sublayer_ratios",7).split(',').map { it.toDouble() })
        assertEquals("0,0,0,0,1,1,1",result["filament_is_mixed"].asJsonArray.joinToString(",") { it.asString })
        assertEquals("0",result["enable_mixed_color_sublayer"].asString)
        // Supports use one real spool, walls keep the mix.
        assertEquals("2",result["support_filament"].asString)
        assertEquals("6",result["outer_wall_filament_id"].asString)
        // Thinner layers keep the shell thickness of the file.
        assertEquals("0.12",result["layer_height"].asString)
        assertEquals("10",result["top_shell_layers"].asString)
        assertEquals("8",result["bottom_shell_layers"].asString)
        assertEquals("0.12",ProcessRules.value("layer_height","0.2",plan))
        assertThrows(IllegalArgumentException::class.java) { choice.copy(height = .04) }
    }
}
