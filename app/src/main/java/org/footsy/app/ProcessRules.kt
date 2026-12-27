package org.footsy.app

/** Positive list for untrusted author settings. No machine commands or expression fields. */
internal object ProcessRules {
    val references = setOf("wall_filament","sparse_infill_filament","solid_infill_filament",
        "support_filament","support_interface_filament","outer_wall_filament_id","inner_wall_filament_id",
        "sparse_infill_filament_id","internal_solid_filament_id","top_surface_filament_id","bottom_surface_filament_id")
    private fun words(s: String) = s.trim().split(Regex("\\s+")).toSet()
    private val patterns = words("""rectilinear alignedrectilinear grid triangles stars cubic line concentric
        honeycomb 3dhoneycomb gyroid hilbertcurve archimedeanchords octagramspiral adaptivecubic
        supportcubic lightning crosshatch monotonic monotonicline auto""")
    private val enums = mapOf(
        "wall_generator" to words("classic arachne"),
        "wall_sequence" to setOf("inner wall/outer wall","outer wall/inner wall","inner-outer-inner wall"),
        "seam_position" to words("aligned aligned_back nearest back random"),
        "support_type" to words("normal(auto) tree(auto) normal(manual) tree(manual)"),
        "support_style" to words("default grid snug tree_slim tree_strong tree_hybrid organic"),
        "brim_type" to words("auto_brim no_brim outer_only inner_only outer_and_inner brim_ears"),
        "ironing_type" to setOf("no ironing","top","topmost","solid"),
        // One object after another needs clearance around the toolhead that nobody has tested on this printer.
        "print_sequence" to setOf("by layer"),
        "fuzzy_skin" to words("none external all"),
        "gap_fill_target" to words("everywhere topbottom nowhere"),
        "draft_shield" to words("disabled limited enabled"),
        "sparse_infill_pattern" to patterns, "internal_solid_infill_pattern" to patterns,
        "top_surface_pattern" to patterns, "bottom_surface_pattern" to patterns,
        "support_base_pattern" to patterns, "support_interface_pattern" to patterns)
    private val flags = words("""detect_thin_wall only_one_wall_first_layer only_one_wall_top infill_combination
        enable_support support_on_build_plate_only support_remove_small_overhang support_interface_loop_pattern
        spiral_mode spiral_mode_smooth fuzzy_skin_first_layer reduce_crossing_wall""")
    private val integers = words("""wall_loops top_shell_layers bottom_shell_layers support_interface_top_layers
        support_interface_bottom_layers tree_support_wall_count skirt_loops skirt_height raft_layers fill_multiline""")
    private val numeric = words("""layer_height initial_layer_print_height outer_wall_line_width inner_wall_line_width
        internal_solid_infill_line_width top_surface_line_width initial_layer_line_width sparse_infill_line_width
        support_line_width min_feature_size top_shell_thickness bottom_shell_thickness top_surface_density
        bottom_surface_density sparse_infill_density sparse_infill_anchor sparse_infill_anchor_max infill_direction
        minimum_sparse_infill_area filter_out_gap_fill infill_wall_overlap support_threshold_angle support_top_z_distance
        support_bottom_z_distance support_object_xy_distance support_interface_spacing support_base_pattern_spacing
        support_angle tree_support_branch_angle tree_support_branch_distance brim_width brim_object_gap skirt_distance
        seam_gap ironing_flow ironing_spacing ironing_inset fuzzy_skin_thickness fuzzy_skin_point_distance""")
    val keys = references + enums.keys + flags + integers + numeric
    private val decimal = Regex("[0-9]{1,5}([.][0-9]{1,8})?%?")

    fun value(key: String, raw: String, plan: CreatorPlan): String? {
        // Orca prints supports with one real filament.
        if (key in references) return (if (key.startsWith("support_")) plan.plain(raw.toInt()) else plan.id(raw.toInt())).toString()
        if (key in flags) return raw.takeIf { it == "0" || it == "1" }
        if (key in enums) {
            val v = if (key in setOf("sparse_infill_pattern","internal_solid_infill_pattern") &&
                raw in setOf("zig-zag","zigzag")) "rectilinear" else raw
            return v.takeIf { it in enums.getValue(key) }
        }
        if (key in integers) {
            val low = if (key == "tree_support_wall_count" || key.startsWith("support_interface")) -1 else 0
            val count = raw.toIntOrNull()?.takeIf { it in low..100 } ?: return null
            return (if (key.endsWith("_shell_layers")) plan.shells(count) else count).toString()
        }
        if (key !in numeric || !decimal.matches(raw)) return null
        val number = raw.removeSuffix("%").toDouble()
        val valid = when {
            key == "layer_height" || key == "initial_layer_print_height" ->
                !raw.endsWith("%") && number in .05..0.32
            key.endsWith("density") -> number <= 100
            key.endsWith("line_width") -> number <= (if (raw.endsWith("%")) 250.0 else 1.0)
            key == "brim_width" -> !raw.endsWith("%") && number <= 50
            else -> number <= 1000
        }
        if (valid && key == "layer_height" && plan.choice.height != null) return plan.choice.height.toString()
        // Below the profile's minimum, Orca lets the tower fall behind and the nozzle dips beside finished layers.
        if (valid && key in setOf("layer_height","initial_layer_print_height") && number < ToolChoice.LOWEST) return ToolChoice.LOWEST.toString()
        return raw.takeIf { valid }
    }
}
