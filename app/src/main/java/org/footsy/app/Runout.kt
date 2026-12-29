package org.footsy.app

/**
 * The print waits because the filament on [head], 1 to 4, ran out. What happens next is up to OpenCreator's own macros,
 * the same ones as behind the buttons on the printer's screen. Footsy only picks one of them.
 */
internal data class Runout(val head: Int,
                           /** What the nozzle printed at. The refill or the other tool gets the same. */
                           val celsius: Int?,
                           /** The printer is parking, loading or changing tools, so it can't take another order. */
                           val busy: Boolean,
                           /** The toolheads that feel filament. */
                           val filled: Set<Int>) {
    val refilled get() = head in filled

    /** Why the print can't go on with the tool [to]. Null when it can. [material] is what the file was sliced for, if known. */
    fun refusal(to: Int, spools: Map<Int, Spool>, material: String?): String? {
        val spool = Limits.on(to, spools)
        val kind = spool?.material?.trim().orEmpty()
        return when {
            to == head || to !in 1..4 -> "This tool can’t take over."
            to !in filled -> "Tool $to is empty."
            // The printer does not know what is loaded. That is common, so the user is asked to look.
            kind.isEmpty() -> null
            material != null && !spool!!.suits(material) -> "Tool $to has $kind, but this print needs $material."
            celsius != null && Limits.family(spool)?.let { celsius !in Limits.nozzle(it) } == true -> "Tool $to has $kind, but this print runs at $celsius°."
            else -> null
        }
    }

    companion object {
        /** The one material of a file. Null when it has several or does not say. */
        fun material(types: String?) = types.orEmpty().split(';', ',').map { it.trim(' ', '"', '[', ']') }.filter { it.isNotEmpty() }.distinct().singleOrNull()?.take(24)
    }
}
