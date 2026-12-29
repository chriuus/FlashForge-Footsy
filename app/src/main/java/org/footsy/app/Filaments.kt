package org.footsy.app

import com.google.gson.JsonObject
import java.util.Locale

/**
 * Orca's own filament profiles for this printer, by brand and type. A profile only changes the numbers that the
 * packer allows, such as temperature, flow and fan. A spool without a profile prints with the generic one.
 */
internal class Filaments(target: JsonObject) {
    class Profile(val name: String, val vendor: String, val family: String, val values: Map<String, String>)

    val all: List<Profile> = target.getAsJsonArray("brands")?.map { it.asJsonObject }?.map { b ->
        Profile(b["name"].asString, b["vendor"].asString, b["family"].asString, b.getAsJsonObject("values").entrySet().associate { it.key to it.value.asString })
    }.orEmpty()

    fun named(name: String?) = all.firstOrNull { it.name == name }

    /** The profile for a spool. A choice made by hand wins. "PLA" never becomes "PLA+", because that would be a guess. */
    fun of(spool: Spool, family: String): Profile? {
        if (spool.profile != null) return named(spool.profile)?.takeIf { it.family == family }
        if (spool.brand.isBlank() || !spool.suits(family)) return null
        val wanted = words(spool.material) - words(spool.brand)
        return all.firstOrNull { it.family == family && words(it.vendor) == words(spool.brand) &&
            words(it.name) - words(it.vendor) == wanted }
    }

    /** Profiles to offer for a spool, its own brand first. */
    fun offer(spool: Spool, family: String) = all.filter { it.family == family && it.name != base(family) }
        .sortedWith(compareBy({ words(it.vendor) != words(spool.brand) }, { it.name.lowercase(Locale.ROOT) }))

    companion object {
        fun load(context: android.content.Context) = Filaments(CreatorExport.target(context))

        /** What a tool prints with when its spool has no profile of its own. */
        fun base(family: String) = if (family == "PETG") "Flashforge HS PETG" else "Generic $family"
    }

    private fun words(text: String) = text.lowercase(Locale.ROOT).split(' ', '-', '_').filter { it.isNotEmpty() }.toSet()
}
