package org.footsy.app

import android.content.Context
import android.net.Uri

/** What Footsy remembers about the user's printer: its address and the spools seen last. Stays on this phone. */
internal class MyPrinter(context: Context) {
    private val prefs = context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)

    val address: String? get() = prefs.getString("printer", null)
    fun remember(address: String) = prefs.edit().putString("printer", address).apply()
    fun forget() { prefs.edit().remove("printer").apply(); readAt = 0; seen = null }

    var advanced: Boolean
        get() = prefs.getBoolean("advanced", false)
        set(on) = prefs.edit().putBoolean("advanced", on).apply()

    /** Tell about a print after Footsy was left. Null until the user decided. */
    var alerts: Boolean?
        get() = if (prefs.contains("alerts")) prefs.getBoolean("alerts", false) else null
        set(on) = prefs.edit().apply { if (on == null) remove("alerts") else putBoolean("alerts", on) }.apply()

    /** The print that [PrintAlerts] follows right now. */
    var following: String?
        get() = prefs.getString("following", null)
        set(file) = prefs.edit().putString("following", file).apply()

    /** A cool plate is on the printer instead of a normal one. */
    var coolPlate: Boolean
        get() = prefs.getBoolean("cool", false)
        set(on) = prefs.edit().putBoolean("cool", on).apply()
    /** The temperature printed on the user's cool plate. Null until it was entered. */
    fun cool(family: String) = prefs.getString("cool$family", null)?.toIntOrNull()?.takeIf { it in Limits.cool(family) }
    fun cool(family: String, celsius: Int) = prefs.edit().putString("cool$family", "$celsius").apply()
    var timelapse: Boolean
        get() = prefs.getBoolean("timelapse", false)
        set(on) = prefs.edit().putBoolean("timelapse", on).apply()
    /** The choices for this model together with the plate it will print on and the timelapse. */
    fun extras(export: CreatorExport) = export.extras.copy(bed = if (coolPlate) export.slots.firstOrNull()?.let { cool(it.material) } else null, timelapse = timelapse)

    /** Files that Footsy sent to a printer, with what it knows about their parts. */
    fun remember(record: PrintParts.Record) = prefs.edit().putString("sent",
        PrintParts.write(listOf(record) + PrintParts.read(prefs.getString("sent", null)).filter { it.sent.name != record.sent.name })).apply()
    /** Null for a file from somewhere else. */
    fun record(file: String) = PrintParts.read(prefs.getString("sent", null)).firstOrNull { it.sent.name == file }

    /** Read from the printer or entered by hand. A spool without a color is loaded but unknown. */
    var spools: Map<Int, Spool>
        get() = runCatching {
            prefs.getString("loaded", null)!!.split(' ').associate {
                val value = it.substringAfter('=').split(',').map(Uri::decode)
                val tool = it.substringBefore('=').split('@').map(String::toInt)
                tool[0] to Spool(value[0].ifEmpty { null }, value.getOrElse(1) { "" }, value.getOrElse(2) { "" }, value.getOrNull(3), tool.getOrNull(1))
            }.also { spools -> require(spools.all { (t, s) -> t in 1..4 && (s.head ?: t) in 1..4 && (s.hex == null || Regex("#[0-9A-Fa-f]{6}").matches(s.hex)) }) }
        }.getOrDefault(emptyMap())
        set(spools) = prefs.edit().remove("spools").apply {
            if (spools.isEmpty()) remove("loaded") else putString("loaded", spools.entries.joinToString(" ") { (tool, s) ->
                "$tool${s.head?.let { "@$it" }.orEmpty()}=" + listOfNotNull(s.hex.orEmpty(), s.material, s.brand, s.profile).joinToString(",") { Uri.encode(it, "#") } })
        }.apply()

    /** The toolhead number to show for each tool. See [Spool.heads]. */
    val heads: Map<Int, Int> get() = Spool.heads(spools)
    fun name(tool: Int) = "Tool ${heads.getValue(tool)}"
    /** Tools in the order of the toolheads. */
    val order: List<Int> get() = heads.let { heads -> (1..4).sortedBy(heads::getValue) }

    /** Keep freshly read spools, with colors and profiles the user picked by hand. */
    fun remember(read: Map<Int, Spool>): Map<Int, Spool> {
        val before = spools
        // Keep a color entered by hand when the printer only knows that something is loaded.
        return read.mapValues { (tool, s) -> (if (s.hex == null) s.copy(hex = before[tool]?.hex) else s)
            .let { if (it.like(before[tool])) it.copy(profile = before[tool]!!.profile) else it } }.also {
            spools = it
            readAt = System.currentTimeMillis()
            seen = read
        }
    }

    /** The same after a look in the background. True when the printer has news. Otherwise a correction by hand stays. */
    fun notice(read: Map<Int, Spool>): Boolean {
        if (read == seen) { if (readAt > 0) readAt = System.currentTimeMillis(); return false }
        remember(read)
        return true
    }

    /** Colors that this selection can really use. A spool of another material cannot stand in for it. */
    fun usable(option: CreatorExport.Option): Map<Int, String> {
        val family = option.slots.firstOrNull()?.material ?: return emptyMap()
        return spools.filterValues { it.hex != null && it.suits(family) }.mapValues { it.value.hex!! }
    }

    /** The filament profile of each tool, for the spools that are really on the printer. A spool still to load prints with the generic one. */
    fun profiles(export: CreatorExport): Map<Int, Filaments.Profile> {
        val choice = export.choice ?: return emptyMap()
        val family = export.slots.first().material
        val here = spools
        return choice.used.mapNotNull { tool ->
            here[tool]?.takeIf { it.hex != null && ToolChoice.near(it.hex, choice.spools.getValue(tool)) }
                ?.let { export.filaments.of(it, family) }?.let { tool to it }
        }.toMap()
    }

    /** Put colors on the tools that already hold them. A choice made by hand stays unless [all]. */
    fun follow(export: CreatorExport, all: Boolean) = export.options.forEach {
        if (all || it.choice == it.suggested) it.arrange(usable(it))
    }

    companion object {
        /** When the spools were last read in this session. Zero when they are old or entered by hand. */
        var readAt = 0L
        /** The last answer of the printer, without corrections. */
        private var seen: Map<Int, Spool>? = null
    }
}
