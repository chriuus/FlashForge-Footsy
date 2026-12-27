package org.footsy.app

/** Compares a sliced file with the spools that are on the printer right now. */
internal object PrintStart {
    /** What stops this print. Empty when every tool holds the filament it was sliced for. */
    fun problems(input: SliceJobs.Input, spools: Map<Int, Spool>): List<String> {
        val family = input.work.rows[input.choice.blends.keys.first() - 1].material
        return problems(input.choice.used, input.choice.spools, input.filaments, family, spools) { input.export.filaments.of(it, family) }
    }

    fun problems(used: Set<Int>, colors: Map<Int, String>, sliced: Map<Int, Filaments.Profile>, family: String,
                 spools: Map<Int, Spool>, profile: (Spool) -> Filaments.Profile?): List<String> = used.sorted().mapNotNull { tool ->
        val spool = spools[tool]
        when {
            spool == null -> "Tool $tool has no filament."
            !spool.suits(family) -> "Tool $tool holds ${spool.material}, but this file is sliced for $family."
            spool.hex != null && ToolChoice.near(spool.hex, colors.getValue(tool)) && profile(spool)?.name != sliced[tool]?.name ->
                "The filament settings for Tool $tool changed since slicing. Slice again."
            else -> null
        }
    }

    /** One line per tool for the last look before a start. */
    fun lines(used: Set<Int>, colors: Map<Int, String>, spools: Map<Int, Spool>): List<String> = used.sorted().map { tool ->
        val spool = spools.getValue(tool)
        "Tool $tool: " + spool.title.ifEmpty { "unknown filament" } + when {
            spool.hex == null -> ", color not known"
            ToolChoice.near(spool.hex, colors.getValue(tool)) -> ""
            else -> " in a different color than you chose"
        }
    }
}
