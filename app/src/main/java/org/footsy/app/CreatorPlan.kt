package org.footsy.app

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlin.math.*

// Based on the AGPL FF-3MF-Converter config and paint rules. Tool numbers and
// project rows are one-based. Orca writes T<row-1> and ignores filament_map when it
// selects a tool, so each physical color is placed on the row of its chosen tool.
// Paint, recipes and references follow the same row map. Skipped tools get unused rows.
// Colors that share a tool become one row. A color made from several spools becomes one of
// Orca's own mixed rows, which alternates whole layers. Both need an explicit choice.
internal class ToolLimit(val colors: List<ColorRow>) : IllegalArgumentException("Requires ${colors.size} physical tools")

/** The tower grows when layers get thinner, so a plate can fit at one height and not at another. */
internal class TowerSpace(plate: Int) : IllegalArgumentException("No free space for the prime tower on plate $plate. " +
    "Thinner layers need a larger tower, so try thicker layers. Otherwise move a model or turn one off in the plate view.")

/** [large] is a model that has no place on the bed the way it lies. */
internal class OffBed(large: Placement?) : IllegalArgumentException(if (large == null)
    "Something on this plate is outside your printer’s 256 mm bed. Move it in the plate view." else {
    val size = large.bounds.run { "%.0f × %.0f mm and %.0f mm tall".format(r-l, t-b, height) }
    if (BedFit.turnToFit(large) != null) "A part here is $size. It only fits your 256 mm bed when it is turned. You can turn it in Arrange models."
    else "Too large for your printer. A part here is $size. Your printer has room for 256 × 256 × 256 mm. You can make it smaller in Arrange models."
})

/** The user turned off every model that this copy would contain. */
internal class NothingToPrint(plate: Int) : IllegalArgumentException("Everything on plate $plate is turned off.")

internal class CreatorPlan(val project: Project, used: Set<Int>, choice: ToolChoice? = null,
                           val selection: PlateSelection? = null,
                           /** Filament profile per tool. A tool without one prints with the generic profile. */
                           val filaments: Map<Int, Filaments.Profile> = emptyMap(), val extras: Extras = Extras()) {
    /** Every source color the selection needs. */
    val colors: List<ColorRow>
    /** One project row. [parts] are tool numbers with their share when the row is a mix. */
    class Row(val hex: String, val parts: Map<Int, Double> = emptyMap(), val gradient: Gradient? = null)
    /** The tools that are really used. */
    val physical: List<Int>
    val mixes: List<Row>
    val rows: List<Row>
    val tools: List<Int>
    val choice: ToolChoice
    private val remap = IntArray(project.rows.size + 1)

    init {
        val needed = mutableSetOf<Int>()
        // Whole projects retain unused recipes. Separate plates need only their own dependencies.
        val recipes = project.mixes.filter { selection?.number == null || it.id in used }
        for (id in used + recipes.map { it.id }) {
            require(id in 1..project.rows.size)
            needed.addAll(project.rows[id-1].recipe?.ids ?: listOf(id))
        }
        colors = project.physical.filter { it.id in needed }
        require(colors.isNotEmpty())
        if (choice == null && colors.size > 4) throw ToolLimit(colors)
        val tool = choice ?: ToolChoice.direct(colors)
        this.choice = tool
        require(tool.blends.keys == needed)
        physical = tool.used.toList()
        for (t in physical) require(colors.filter { t in tool.blends.getValue(it.id).parts }.map { it.material }.toSet().size == 1) {
            "Only colors of the same material can share a tool"
        }
        val list = (1..physical.max()).map { Row(if (it in physical) tool.spools.getValue(it) else "#808080") }.toMutableList()
        // Two colors with the same recipe are one row, so they never need a tool change between them.
        val made = mutableMapOf<Blend, Int>()
        for (row in colors) {
            val blend = tool.blends.getValue(row.id)
            remap[row.id] = blend.tool ?: made.getOrPut(blend) {
                val printed = tool.printed(row, project.rows)
                list.add(Row(printed.hex, printed.parts))
                list.size
            }
        }
        for (row in recipes) {
            val printed = tool.printed(row, project.rows)
            remap[row.id] = printed.parts.keys.singleOrNull() ?: run {
                list.add(Row(printed.hex, printed.parts, printed.gradient))
                list.size
            }
        }
        rows = list
        mixes = list.filter { it.parts.isNotEmpty() }
        require(rows.size <= 32) { "Orca paint supports at most 32 rows. Try lower tool numbers." }
        tools = rows.mapIndexed { i, row -> row.parts.keys.firstOrNull() ?: (i+1) }
    }

    /** One real tool for a color, for settings where a mix makes no sense. */
    fun plain(old: Int) = choice.blends[old]?.main ?: id(old)

    /** Keep shells as thick as the author made them when layers get thinner. */
    fun shells(layers: Int): Int {
        val height = choice.height ?: return layers
        return ceil(layers*maxOf(1.0, sourceHeight/height)-1e-6).toInt().coerceAtMost(100)
    }
    private var sourceHeight = .2

    fun maps(old: Int) = remap[old] != 0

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
        sourceHeight = (source["layer_height"] ?: config["layer_height"])?.asString?.toDoubleOrNull() ?: .2
        val families = colors.map { it.material }.toSet()
        require(families.size == 1) { "Mixed material families need separate compatibility review" }
        val material = requireNotNull(target.getAsJsonObject("materials").get(families.single())) {
            "No reviewed local filament profile"
        }.asJsonObject
        val n = rows.size
        fun list(key: String, values: List<String>) = config.add(key, JsonArray().apply { values.forEach { add(it) } })
        // A mix has no filament of its own. Orca prints it with the filaments of its parts.
        val profiles = tools.map { filaments[it] }
        require(profiles.all { it == null || it.family == families.single() && material.keySet().containsAll(it.values.keys) })
        for ((key, value) in material.entrySet()) list(key, profiles.map { it?.values?.get(key) ?: value.asString })
        if (material.has("filament_vendor")) list("filament_vendor", profiles.map { it?.vendor ?: material["filament_vendor"].asString })
        // Prevent desktop Orca from resolving these to its two-tool generic presets.
        val preset = material.get("filament_settings_id")?.asString ?: families.single()
        list("filament_settings_id", profiles.map { "OpenCreator ${it?.name ?: preset} (project)" })
        fun byRow(key: String, get: (Row) -> String) = list(key, rows.map(get))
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
        for ((key, value) in extras.settings) config.addProperty(key, value)
        extras.bed?.let { bed ->
            require(bed in Limits.cool(families.single()))
            config.addProperty("curr_bed_type", Extras.COOL_PLATE)
            for (key in Extras.COOL) list(key, List(n) { "$bed" })
        }
        if (extras.timelapse) config.addProperty("layer_change_gcode", config["layer_change_gcode"].asString.also { require("SET_PRINT_STATS_INFO CURRENT_LAYER=" in it) } + "\n" + Extras.FRAME)
        if (choice.height == null && sourceHeight < ToolChoice.LOWEST)
            notes.add("Raised the layer height to ${ToolChoice.LOWEST} mm, the thinnest for this printer.")
        if (source["print_sequence"]?.asString == "by object") notes.add("Prints all models layer by layer, not one after another.")
        if (choice.height != null) for (key in listOf("layer_height","top_shell_layers","bottom_shell_layers")) {
            val own = config[key]
            if (key == "layer_height") config.addProperty(key, choice.height.toString())
            else if (own != null && !source.has(key)) config.addProperty(key, shells(own.asInt).toString())
        }
        config.addProperty("gcode_label_objects", "1")
        config.addProperty("exclude_object", "1")
        config.addProperty("enable_arc_fitting", "disabled")
        config.addProperty("gcode_skip_config_block", "0")
        config.addProperty("filament_map_mode", "Manual")
        config.addProperty("enable_mixed_color_sublayer", flag(project.sublayers))
        byRow("filament_colour") { it.hex }
        byRow("filament_is_mixed") { flag(it.parts.isNotEmpty()) }
        byRow("filament_mixed_components") { it.parts.keys.joinToString(",") }
        byRow("filament_mixed_sublayer_ratios") { fractions(it.parts.values.toList()) }
        byRow("filament_mixed_gradient") { flag(it.gradient != null) }
        byRow("filament_mixed_gradient_range") { fractions(it.gradient?.range) }
        byRow("filament_mixed_gradient_per_part") { flag(it.gradient?.perPart == true) }
        byRow("filament_mixed_gradient_curve") { row ->
            val curve = row.gradient?.curve.orEmpty()
            if (curve.isNotEmpty()) {
                row.gradient!!.weights()
                require(curve.split('|').all { knot -> knot.split(',').all {
                    it.length in 1..24 && it.toDoubleOrNull()?.let { x -> x.isFinite() && abs(x) <= 1e6 } == true
                } })
            }
            curve
        }
        for (key in listOf("filament_map","filament_map_2")) list(key, tools.map(Int::toString))
        list("filament_printable", List(n) { "15" })
        // Names the filament of every column. Without it Orca prints all tools with the settings of the first.
        list("filament_self_index", List(n) { "${it + 1}" })
        list("filament_volume_map", List(n) { "0" })
        list("extruder_type", List(4) { "Direct Drive" })
        list("flush_volumes_matrix", List(n*n) { "0" })
        list("print_compatible_printers", listOf(config["printer_settings_id"].asString))
        list("inherits_group", List(n+2) { "" })
        config.addProperty("enable_prime_tower", flag(physical.size > 1))
        // Thin layers need more tower. A wider one is less deep and can fit where the usual shape does not.
        val width = config["prime_tower_width"]?.asDouble ?: 0.0
        var full: TowerSpace? = null
        val positions = (listOf(width) + WIDER.filter { it > width && physical.size > 1 }).firstNotNullOfOrNull { wide ->
            if (wide != width) config.addProperty("prime_tower_width", "%.0f".format(java.util.Locale.ROOT, wide))
            val moved = mutableSetOf<String>()
            try { project.plates.map { tower(it, config, moved) }.also { notes.addAll(moved) } }
            catch (e: TowerSpace) { full = full ?: e; null }
        } ?: throw full!!
        if (width != 0.0 && config["prime_tower_width"].asDouble != width) notes.add("Made the prime tower wider to fit.")
        list("wipe_tower_x", positions.map { it.first.toString() })
        list("wipe_tower_y", positions.map { it.second.toString() })
        config.addProperty("wipe_tower_rotation_angle", "0")
        val changed = config.keySet().filter { config[it] != original[it] }.sorted()
        val fil = changed.filter { it.startsWith("filament_") &&
            (!material.has(it) || it == "filament_settings_id") }
        val process = changed.filter { it in ProcessRules.keys || it in setOf("wipe_tower_x","wipe_tower_y","prime_tower_width") ||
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
        // A tower that was dragged in the plate view starts where it was put. Otherwise use the place from
        // the file, or the place that the plate view shows.
        val placed = plate.tower?.takeIf { it.dx != 0f || it.dy != 0f }?.bounds
        val x = placed?.l?.toDouble() ?: project.layout.towerX.getOrNull(index)?.toDouble() ?: plate.tower?.initial?.l?.toDouble() ?: 148.0
        val y = placed?.b?.toDouble() ?: project.layout.towerY.getOrNull(index)?.toDouble() ?: plate.tower?.initial?.b?.toDouble() ?: 148.0
        if (physical.size == 1) return 148.0 to 148.0
        val width = num("prime_tower_width")
        val height = plate.printing.maxOf { it.bounds.height } - plate.printing.minOf { p -> p.parts.minOf { it.floor }*p.size }.toDouble()
        val layer = minOf(num("layer_height"), c["initial_layer_print_height"]?.asDouble ?: 1.0).coerceAtLeast(.05)
        // Same size rule as Orca's estimate_wipe_tower_footprint() for this profile. Its mixed
        // sublayers are not modelled there, so those projects keep a deeper reserve. Mixes of
        // whole layers never visit more than the loaded tools in one layer.
        val purge = num("prime_volume")*(physical.size-1)/(layer*width)*1.2
        val depth = if (mixes.isNotEmpty() && project.sublayers) maxOf(48.0, width, ceil(num("prime_volume")*(physical.size+1)/(layer*width))+8)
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
        val models = Footprint(plate.printing)
        // Supports can stand a little outside the model, so keep away from them where the plate has room.
        for (room in if (c["enable_support"]?.asString == "1") listOf(gap+6, gap) else listOf(gap)) {
            fun clear(px: Double, py: Double) = px in sideX..maxX && py in sideY..maxY &&
                models.clear(px-sideX-room, py-sideY-room, px+width+sideX+room, py+depth+sideY+room)
            if (clear(x,y)) return x to y
            val best = generateSequence(sideX) { it+2 }.takeWhile { it <= maxX }.flatMap { px ->
                generateSequence(sideY) { it+2 }.takeWhile { it <= maxY }.map { py -> px to py }
            }.filter { clear(it.first,it.second) }.minByOrNull { hypot(it.first-x,it.second-y) } ?: continue
            notes.add("Moved tower on plate ${plate.number}")
            return best
        }
        throw TowerSpace(plate.number)
    }

    private companion object { val WIDER = listOf(35.0, 45.0, 60.0) }

    /** Orca's minimum tower depth for a height, from WipeTower::min_depth_per_height. */
    private fun stableDepth(height: Double): Double {
        val steps = listOf(5.0 to 5.0, 100.0 to 20.0, 250.0 to 40.0, 350.0 to 60.0)
        if (height <= steps.first().first) return steps.first().second
        val (low, high) = steps.zipWithNext().firstOrNull { height <= it.second.first } ?: return steps.last().second
        return low.second+(height-low.first)/(high.first-low.first)*(high.second-low.second)
    }
}
