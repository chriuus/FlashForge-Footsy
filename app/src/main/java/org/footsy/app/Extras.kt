package org.footsy.app

/**
 * Strength, brim and supports the way the user wants them for this model. Orca makes them; this only sets its own
 * options. A choice replaces what the file says, for the whole project and for single models in it. [walls] and
 * [infill], in percent, are null for what the file says.
 */
internal data class Extras(val brim: Brim = Brim.FILE, val support: Support = Support.FILE,
                           val walls: Int? = null, val infill: Int? = null, val pattern: Pattern = Pattern.FILE) {
    init { require((walls == null || walls in WALLS) && (infill == null || infill in 0..100)) }

    enum class Pattern(val title: String, val detail: String?, val value: String?) {
        FILE("As in the file", null, null),
        GRID("Grid", "Fast. Right for most prints.", "grid"),
        GYROID("Gyroid", "Waves that are strong in every direction. Slower.", "gyroid"),
        CUBIC("Cubic", "Tilted cubes, strong in every direction.", "cubic"),
        ADAPTIVE("Adaptive cubic", "Cubic with larger gaps deep inside. Saves filament in big models.", "adaptivecubic"),
        HONEYCOMB("Honeycomb", "Strong from above. Slow and uses more filament.", "honeycomb"),
        LIGHTNING("Lightning", "Only holds up the top surfaces. Least filament, not for parts under load.", "lightning")
    }

    enum class Brim(val title: String, val detail: String?, val settings: Map<String, String>) {
        FILE("As in the file", null, emptyMap()),
        NONE("No brim", null, mapOf("brim_type" to "no_brim")),
        NORMAL("Brim", "5 mm around the first layer. Helps small or tall models stick.", mapOf("brim_type" to "outer_only", "brim_width" to "5")),
        WIDE("Wide brim", "10 mm. For large models that lift at the edges.", mapOf("brim_type" to "outer_only", "brim_width" to "10"))
    }

    enum class Support(val title: String, val detail: String?, val settings: Map<String, String>) {
        FILE("As in the file", null, emptyMap()),
        NONE("No supports", null, mapOf("enable_support" to "0")),
        TREE("Tree supports", "Easy to remove and saves filament. Right for most models.", on("tree(auto)", "0")),
        PLATE("Tree supports from the plate only", "Never stands on the model itself, so it leaves no marks there.", on("tree(auto)", "1")),
        NORMAL("Normal supports", "Straight walls. Steadier under large flat areas.", on("normal(auto)", "0"))
    }

    val settings get() = brim.settings + support.settings + listOfNotNull(
        walls?.let { WALL to "$it" }, infill?.let { INFILL to "$it%" },
        // Several lines side by side may not fit the other pattern.
        pattern.value?.let { PATTERN to it }, pattern.value?.let { LINES to "1" })
    /**
     * Settings of a single model or part that would undo the choice. A [modifier] is an area inside a model that the
     * author made stronger or lighter on purpose, so it keeps its walls and infill.
     */
    fun replaces(key: String, modifier: Boolean = false) = brim != Brim.FILE && key in BRIM ||
        support != Support.FILE && key in SUPPORT || !modifier && (walls != null && key == WALL ||
        infill != null && key == INFILL || pattern != Pattern.FILE && (key == PATTERN || key == LINES))

    companion object {
        const val WALL = "wall_loops"
        const val INFILL = "sparse_infill_density"
        private const val PATTERN = "sparse_infill_pattern"
        private const val LINES = "fill_multiline"
        val WALLS = 1..8
        private val BRIM = setOf("brim_type", "brim_width")
        private val SUPPORT = setOf("enable_support", "support_type", "support_style", "support_on_build_plate_only")
        // The style in the file may only fit the other type, so Orca picks its usual one.
        private fun on(type: String, plate: String) = mapOf("enable_support" to "1", "support_type" to type,
            "support_style" to "default", "support_on_build_plate_only" to plate)
    }
}
