package org.footsy.app

/**
 * What a filament can take, in °C. OpenCreator itself allows 350 °C and even moves filament through a cold nozzle, so
 * these limits are the only ones. They hold for sliced files and for changes by hand.
 */
internal object Limits {
    fun nozzle(family: String) = if (family == "PLA") 180..240 else 210..260
    fun bed(family: String) = if (family == "PLA") 70 else 90
    /** What a cool plate can ask for. The number is printed on the plate, so the user enters it. */
    fun cool(family: String) = 25..bed(family)
    /** A bed that cools down lets go of the print, so by hand it stays above this while printing. */
    const val HOLD = 35
    /** Percent of the sliced amount. */
    val FLOW = 80..120

    /** PLA or PETG. Null when the printer does not know the material or when Footsy does not know its limits. */
    fun family(spool: Spool?) = spool?.takeIf { it.material.isNotBlank() }?.let { s -> listOf("PLA", "PETG").firstOrNull(s::suits) }
    /** The spool on a toolhead, 1 to 4. */
    fun on(head: Int, spools: Map<Int, Spool>) = Spool.heads(spools).entries.firstOrNull { it.value == head }?.let { spools[it.key] }
}
