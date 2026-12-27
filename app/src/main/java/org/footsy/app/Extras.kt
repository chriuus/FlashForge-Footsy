package org.footsy.app

/**
 * Brim and supports the way the user wants them for this model. Orca makes them; this only sets its own options.
 * A choice replaces what the file says, for the whole project and for single models in it.
 */
internal data class Extras(val brim: Brim = Brim.FILE, val support: Support = Support.FILE) {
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

    val settings get() = brim.settings + support.settings
    /** Settings of a single model or part that would undo the choice. */
    fun replaces(key: String) = brim != Brim.FILE && key in BRIM || support != Support.FILE && key in SUPPORT

    companion object {
        private val BRIM = setOf("brim_type", "brim_width")
        private val SUPPORT = setOf("enable_support", "support_type", "support_style", "support_on_build_plate_only")
        // The style in the file may only fit the other type, so Orca picks its usual one.
        private fun on(type: String, plate: String) = mapOf("enable_support" to "1", "support_type" to type,
            "support_style" to "default", "support_on_build_plate_only" to plate)
    }
}
