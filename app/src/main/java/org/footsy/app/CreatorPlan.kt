package org.footsy.app

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.*

// Based on the AGPL FF-3MF-Converter config and paint rules. Tool numbers and
// project rows are one-based. Orca writes T<row-1> and ignores filament_map when it
// selects a tool, so each physical color is placed on the row of its chosen tool.
// Paint, recipes and references follow the same row map. Skipped tools get unused rows.
// Colors that share a tool are written as that tool's lead color. This needs an explicit choice.
internal class ToolLimit(val colors: List<ColorRow>) : IllegalArgumentException("Requires ${colors.size} physical tools")

internal class CreatorPlan(val project: Project, used: Set<Int>, choice: ToolChoice? = null,
                           val selection: PlateSelection? = null) {
    /** Every source color the selection needs. */
    val colors: List<ColorRow>
    /** The colors that are really loaded, one per used tool. */
    val physical: List<ColorRow>
    val mixes: List<ColorRow>
    val rows: List<ColorRow>
    val tools: List<Int>
    val choice: ToolChoice
    private val remap = IntArray(project.rows.size + 1)

    init {
        val needed = mutableSetOf<Int>()
        // Whole projects retain unused recipes. Separate plates need only their own dependencies.
        val recipes = project.mixes.filter { selection == null || it.id in used }
        for (id in used + recipes.map { it.id }) {
            require(id in 1..project.rows.size)
            needed.addAll(project.rows[id-1].recipe?.ids ?: listOf(id))
        }
        colors = project.physical.filter { it.id in needed }
        require(colors.isNotEmpty())
        if (choice == null && colors.size > 4) throw ToolLimit(colors)
        val tool = choice ?: ToolChoice.direct(colors.map { it.id })
        this.choice = tool
        require(tool.tools.keys == needed)
        require(tool.merged.all { project.rows[it-1].material == project.rows[tool.printed(it)-1].material }) {
            "Only colors of the same material can share a tool"
        }
        physical = colors.filter { tool.printed(it.id) == it.id }
        val byTool = tool.leads.mapValues { project.rows[it.value-1] }
        val changed = recipes.map { tool.apply(it, project.rows) }
        mixes = changed.filter { it.recipe != null }
        rows = (1..byTool.keys.max()).map { byTool[it] ?: ColorRow(0,"#808080",physical.first().material,null) } + mixes
        require(rows.size <= 32) { "Orca paint supports at most 32 rows. Try lower tool numbers." }
        rows.forEachIndexed { i, row -> if (row.id != 0) remap[row.id] = i+1 }
        for (row in colors) remap[row.id] = tool.tools.getValue(row.id)
        for ((old, new) in recipes.zip(changed)) if (new.recipe == null)
            remap[old.id] = tool.tools.getValue(old.recipe!!.ids.first())
        tools = rows.mapIndexed { i, row -> row.recipe?.let { tool.tools.getValue(it.ids.first()) } ?: (i+1) }
    }

    fun id(old: Int): Int {
        require(old in remap.indices && (old == 0 || remap[old] != 0)) { "Unmapped filament" }
        return remap[old]
    }

    fun paint(code: String): String {
        require(code.length in 1..65536)
        var pos = code.length
        fun next(): Int {
            require(pos > 0)
            return code[--pos].digitToInt(16)
        }
        val out = StringBuilder(code.length)
        fun emit(n: Int) { out.append("0123456789ABCDEF"[n]) }
        fun node(depth: Int) {
            require(depth <= 24)
            val op = next()
            val split = op and 3
            val side = op shr 2
            if (split > 0) {
                require(side <= 2 && (split != 3 || side == 0))
                emit(op)
                repeat(split + 1) { node(depth + 1) }
            } else {
                var state = side
                if (side == 3) {
                    do {
                        val ext = next()
                        state += ext
                        require(state <= project.rows.size)
                    } while (ext == 15)
                }
                val mapped = id(state)
                if (mapped < 3) emit(mapped * 4) else {
                    emit(12)
                    if (mapped >= 18) emit(15)
                    emit((mapped-3) % 15)
                }
            }
        }
        node(0)
        require(pos == 0)
        return out.reverse().toString()
    }

    fun configure(target: JsonObject, source: JsonObject, notes: MutableSet<String>): JsonObject {
        val config = target.getAsJsonObject("base").deepCopy()
        require(config["printer_settings_id"].asString == "Flashforge Creator 5 0.4" &&
            config["gcode_flavor"].asString == "klipper" &&
            config["nozzle_diameter"].asJsonArray.map { it.asString } == List(4) { "0.4" })
        val original = config.deepCopy()
        val families = colors.map { it.material }.toSet()
        require(families.size == 1) { "Mixed material families need separate compatibility review" }
        val material = requireNotNull(target.getAsJsonObject("materials").get(families.single())) {
            "No reviewed local filament profile"
        }.asJsonObject
        val n = rows.size
        fun list(key: String, values: List<String>) = config.add(key, JsonArray().apply { values.forEach { add(it) } })
        for ((key, value) in material.entrySet()) list(key, List(n) { value.asString })
        // Prevent desktop Orca from resolving these to its two-tool generic presets.
        val preset = material.get("filament_settings_id")?.asString ?: families.single()
        list("filament_settings_id", List(n) { "OpenCreator $preset (project)" })
        fun byRow(key: String, get: (ColorRow) -> String) = list(key, rows.map(get))
        fun flag(value: Boolean) = if (value) "1" else "0"
        fun fractions(values: List<Double>?) = values.orEmpty().joinToString(",") {
            java.math.BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()
        }
        for ((key, value) in source.entrySet()) {
            if (key !in ProcessRules.keys) continue
            require(value.isJsonPrimitive) { "Unsupported author setting format" }
            val safe = ProcessRules.value(key, value.asString, this)
            if (safe == null) notes.add("Target default for $key") else config.addProperty(key, safe)
        }
        config.addProperty("gcode_label_objects", "1")
        config.addProperty("exclude_object", "1")
        config.addProperty("enable_arc_fitting", "disabled")
        config.addProperty("gcode_skip_config_block", "0")
        config.addProperty("filament_map_mode", "Manual")
        config.addProperty("enable_mixed_color_sublayer", flag(project.sublayers))
        byRow("filament_colour") { it.hex }
        byRow("filament_is_mixed") { flag(it.recipe != null) }
        byRow("filament_mixed_components") { row -> row.recipe?.ids.orEmpty().joinToString(",") { id(it).toString() } }
        byRow("filament_mixed_sublayer_ratios") { fractions(it.recipe?.ratios) }
        byRow("filament_mixed_gradient") { flag(it.recipe?.gradient != null) }
        byRow("filament_mixed_gradient_range") { fractions(it.recipe?.gradient?.range) }
        byRow("filament_mixed_gradient_per_part") { flag(it.recipe?.gradient?.perPart == true) }
        byRow("filament_mixed_gradient_curve") { row ->
            val curve = row.recipe?.gradient?.curve.orEmpty()
            if (curve.isNotEmpty()) {
                row.recipe!!.gradient!!.weights()
                require(curve.split('|').all { knot -> knot.split(',').all {
                    it.length in 1..24 && it.toDoubleOrNull()?.let { x -> x.isFinite() && abs(x) <= 1e6 } == true
                } })
            }
            curve
        }
        for (key in listOf("filament_map","filament_map_2")) list(key, tools.map(Int::toString))
        list("filament_printable", List(n) { "15" })
        list("filament_volume_map", List(n) { "0" })
        list("extruder_type", List(4) { "Direct Drive" })
        list("flush_volumes_matrix", List(n*n) { "0" })
        list("print_compatible_printers", listOf(config["printer_settings_id"].asString))
        list("inherits_group", List(n+2) { "" })
        config.addProperty("enable_prime_tower", flag(physical.size > 1))
        val positions = project.plates.map { tower(it, config, notes) }
        list("wipe_tower_x", positions.map { it.first.toString() })
        list("wipe_tower_y", positions.map { it.second.toString() })
        config.addProperty("wipe_tower_rotation_angle", "0")
        val changed = config.keySet().filter { config[it] != original[it] }.sorted()
        val fil = changed.filter { it.startsWith("filament_") &&
            (!material.has(it) || it == "filament_settings_id") }
        val process = changed.filter { it in ProcessRules.keys || it in setOf("wipe_tower_x","wipe_tower_y") ||
            it in setOf("enable_mixed_color_sublayer","enable_prime_tower","flush_volumes_matrix") }
        list("different_settings_to_system", listOf(process.joinToString(";")) +
            List(n) { i -> fil.filter { key ->
                val value = config[key]
                !value.isJsonArray || value.asJsonArray[i].asString.isNotEmpty()
            }.joinToString(";") } + "")
        return config
    }

    private fun tower(plate: Plate, c: JsonObject, notes: MutableSet<String>): Pair<Double,Double> {
        fun num(key: String) = c[key].asDouble
        val index = plate.number-1
        val x = project.layout.towerX.getOrNull(index)?.toDouble() ?: 148.0
        val y = project.layout.towerY.getOrNull(index)?.toDouble() ?: 148.0
        if (physical.size == 1) return 148.0 to 148.0
        val width = num("prime_tower_width")
        val height = plate.objects.maxOf { it.initial.height } - plate.objects.flatMap { it.parts }.minOf { it.floor }.toDouble()
        val layer = minOf(num("layer_height"), c["initial_layer_print_height"]?.asDouble ?: 1.0).coerceAtLeast(.05)
        // Same size rule as Orca's estimate_wipe_tower_footprint() for this profile. Its mixed
        // sublayers are not modelled there, so those projects keep a deeper reserve.
        val purge = num("prime_volume")*(physical.size-1)/(layer*width)*1.2
        val depth = if (mixes.isNotEmpty()) maxOf(48.0, width, ceil(num("prime_volume")*(physical.size+1)/(layer*width))+8)
            else maxOf(purge, stableDepth(height))*1.1
        // The stability cone is centered on the tower and adds area only beyond its body.
        val radius = if (c["wipe_tower_wall_type"].asString == "cone")
            height*tan(Math.toRadians(num("wipe_tower_cone_angle")/2)) else 0.0
        val brim = num("prime_tower_brim_width")+2
        val sideX = brim+(radius-width/2).coerceAtLeast(0.0)
        val sideY = brim+(radius-depth/2).coerceAtLeast(0.0)
        val gap = 3+if (c["brim_type"]?.asString == "no_brim") 0.0 else num("brim_width")
        val maxX = 256-width-sideX
        val maxY = 256-depth-sideY
        val models = Footprint(plate.objects)
        fun clear(px: Double, py: Double) = px in sideX..maxX && py in sideY..maxY &&
            models.clear(px-sideX-gap, py-sideY-gap, px+width+sideX+gap, py+depth+sideY+gap)
        if (clear(x,y)) return x to y
        val best = generateSequence(sideX) { it+2 }.takeWhile { it <= maxX }.flatMap { px ->
            generateSequence(sideY) { it+2 }.takeWhile { it <= maxY }.map { py -> px to py }
        }.filter { clear(it.first,it.second) }.minByOrNull { hypot(it.first-x,it.second-y) }
        requireNotNull(best) { "No free space for the prime tower on plate ${plate.number}. Move or remove a model in Orca first." }
        notes.add("Moved tower on plate ${plate.number}")
        return best
    }

    /** Orca's minimum tower depth for a height, from WipeTower::min_depth_per_height. */
    private fun stableDepth(height: Double): Double {
        val steps = listOf(5.0 to 5.0, 100.0 to 20.0, 250.0 to 40.0, 350.0 to 60.0)
        if (height <= steps.first().first) return steps.first().second
        val (low, high) = steps.zipWithNext().firstOrNull { height <= it.second.first } ?: return steps.last().second
        return low.second+(height-low.first)/(high.first-low.first)*(high.second-low.second)
    }
}
