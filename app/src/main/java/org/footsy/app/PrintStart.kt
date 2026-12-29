package org.footsy.app

/** Compares a sliced file with the spools that are on the printer right now. Filaments are compared by the name of their profile. */
internal object PrintStart {
    /** What stops this print. Empty when every tool holds the filament it was sliced for. */
    fun problems(input: SliceJobs.Input, spools: Map<Int, Spool>): List<String> {
        val family = input.work.rows[input.choice.blends.keys.first() - 1].material
        return problems(input.choice.used, input.choice.spools, input.filaments.mapValues { it.value.name }, family, spools) { input.export.filaments.of(it, family) }
    }

    fun problems(used: Set<Int>, colors: Map<Int, String>, sliced: Map<Int, String>, family: String,
                 spools: Map<Int, Spool>, profile: (Spool) -> Filaments.Profile?): List<String> = order(used, spools).mapNotNull { tool ->
        val spool = spools[tool]
        val name = "Tool ${Spool.heads(spools).getValue(tool)}"
        val wanted = colors.getValue(tool)
        // The color is there, but the file would print with another tool. That happens when the printer's tool map changes.
        // A tool that holds its own color does not count, because two spools can look alike.
        fun fits(t: Int, color: String?) = color != null && spools[t]?.hex?.let { ToolChoice.near(it, color) } == true
        val moved = if (spool?.hex == null || fits(tool, wanted)) null else
            spools.keys.firstOrNull { it != tool && fits(it, wanted) && !(it in used && fits(it, colors[it])) }
        when {
            moved != null -> "The color this file prints with $name is on Tool ${Spool.heads(spools).getValue(moved)}. Check the spools of the model and slice again."
            spool == null -> "$name has no filament."
            !spool.suits(family) -> "$name holds ${spool.material}, but this file is sliced for $family."
            spool.hex != null && ToolChoice.near(spool.hex, colors.getValue(tool)) && (profile(spool)?.name ?: Filaments.base(family)) != (sliced[tool] ?: Filaments.base(family)) ->
                "The filament settings for $name changed since slicing. Slice again."
            else -> null
        }
    }

    /** The tools in the order of their toolheads. */
    fun order(used: Set<Int>, spools: Map<Int, Spool>) = Spool.heads(spools).let { heads -> used.sortedBy(heads::getValue) }

    /** One line per tool for the last look before a start, in [order]. */
    fun lines(used: Set<Int>, colors: Map<Int, String>, spools: Map<Int, Spool>): List<String> = order(used, spools).map { tool ->
        val spool = spools.getValue(tool)
        "Tool ${Spool.heads(spools).getValue(tool)}: " + spool.title.ifEmpty { "unknown filament" } + when {
            spool.hex == null -> ", color not known"
            ToolChoice.near(spool.hex, colors.getValue(tool)) -> ""
            else -> " in a different color than you chose"
        }
    }
}
