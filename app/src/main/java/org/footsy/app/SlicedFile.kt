package org.footsy.app

import com.google.gson.JsonObject
import java.io.File
import java.io.RandomAccessFile
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The names of the files that Footsy sends. They carry the model's name, so every phone and the printer can show it. */
internal object JobName {
    private val OWN = Regex("Footsy-(?:([A-Za-z0-9_]{1,40})-)?Plate-([0-9]{1,4})-[0-9]{4}-[0-9]{6}\\.gcode")

    fun of(model: String?, plate: Int, at: Date = Date()): String {
        val plain = Normalizer.normalize(model.orEmpty(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        // A name in another alphabet would leave only crumbs, so the file goes without one.
        val whole = plain.none { it.isLetter() && it !in 'A'..'Z' && it !in 'a'..'z' }
        val title = plain.replace(Regex("[^A-Za-z0-9]+"), "_").take(40).trim('_').takeIf { whole && it.isNotEmpty() }
        return "Footsy-" + title?.let { "$it-" }.orEmpty() + "Plate-$plate-" + SimpleDateFormat("MMdd-HHmmss", Locale.US).format(at) + ".gcode"
    }

    fun mine(file: String) = OWN.matches(file)

    /** What to call a file on the screen. */
    fun title(file: String): String {
        val (model, plate) = OWN.matchEntire(file)?.destructured ?: return file.substringAfterLast('/').removeSuffix(".gcode").replace('_', ' ')
        return model.replace('_', ' ').ifEmpty { "Your Footsy print" } + if (plate.toInt() > 1) ", plate $plate" else ""
    }
}

/** What a sliced file was made for, by tool number 1 to 4. The file says all of this itself, so it also fits one that another phone sent. */
internal data class SlicedFor(val family: String, val colors: Map<Int, String>, val filaments: Map<Int, String>, val sublayers: Boolean,
                              /** For a cool plate. [bed] is the temperature of the first layer, when it is known. */
                              val cool: Boolean = false, val bed: Int? = null,
                              /** The check of every line found the pictures. [parse] does not look for them. */
                              val timelapse: Boolean = false) {
    val plate get() = bed?.let { (if (cool) "Cool plate" else "Normal plate") + ", bed at $it °C" }
    val used get() = colors.keys

    fun write() = JsonObject().apply {
        addProperty("family", family)
        addProperty("sublayers", sublayers)
        addProperty("cool", cool)
        addProperty("timelapse", timelapse)
        bed?.let { addProperty("bed", it) }
        add("tools", JsonObject().apply { colors.forEach { (tool, hex) -> addProperty("$tool", hex + " " + filaments[tool].orEmpty()) } })
    }

    companion object {
        /** OpenCreator reads the same part of a file, and [GcodeCheck] makes sure that all of this is in it. */
        private const val WINDOW = 65536
        private val HEX = Regex("#[0-9A-Fa-f]{6}")

        fun read(file: File): SlicedFor? = RandomAccessFile(file, "r").use {
            val tail = ByteArray(minOf(it.length(), WINDOW.toLong()).toInt())
            it.seek(it.length() - tail.size)
            it.readFully(tail)
            parse(tail.decodeToString())
        }

        /** Null when the file does not say everything clearly. */
        fun parse(tail: String): SlicedFor? {
            fun setting(key: String) = Regex("(?m)^; ${Regex.escape(key)} = (.*)$").findAll(tail).map { it.groupValues[1].trim() }.toList().singleOrNull()
            fun list(key: String) = setting(key)?.split(';')?.map { it.trim().trim('"') }.orEmpty()
            val lengths = setting("filament used [mm]")?.split(',')?.map { it.trim().toDoubleOrNull() ?: return null } ?: return null
            val used = lengths.indices.filter { lengths[it] > 0 }
            val families = list("filament_type")
            val family = used.map { families.getOrNull(it) }.distinct().singleOrNull() ?: return null
            val colors = list("filament_colour")
            val names = list("filament_settings_id")
            if (family !in setOf("PLA", "PETG") || used.any { it > 3 || !HEX.matches(colors.getOrNull(it).orEmpty()) }) return null
            val cool = when (setting("curr_bed_type")) { null, Extras.NORMAL_PLATE -> false; Extras.COOL_PLATE -> true; else -> return null }
            val bed = setting(if (cool) Extras.COOL[1] else "textured_plate_temp_initial_layer")?.split(',')?.getOrNull(used.first())?.trim()?.toIntOrNull()
            return SlicedFor(family, used.associate { it + 1 to colors[it].uppercase(Locale.ROOT) },
                used.associate { it + 1 to filament(names.getOrNull(it).orEmpty()) }, setting("enable_mixed_color_sublayer") == "1", cool, bed)
        }

        /** "OpenCreator SUNLU PLA+ (project)" is the profile "SUNLU PLA+". */
        private fun filament(id: String) = id.removePrefix("OpenCreator ").removeSuffix(" (project)").substringBefore(" @")

        fun read(o: JsonObject?): SlicedFor? = runCatching {
            val tools = o!!.getAsJsonObject("tools").entrySet().associate { it.key.toInt() to it.value.asString }
            require(tools.isNotEmpty() && tools.all { (tool, text) -> tool in 1..4 && HEX.matches(text.substringBefore(' ')) })
            SlicedFor(o["family"].asString, tools.mapValues { it.value.substringBefore(' ') }, tools.mapValues { it.value.substringAfter(' ') }, o["sublayers"].asBoolean,
                o["cool"]?.asBoolean == true, o["bed"]?.asInt, o["timelapse"]?.asBoolean == true)
        }.getOrNull()
    }
}

/** A finished timelapse on the printer. Moonraker Timelapse names it after the file that was printed. */
internal data class Video(val file: String, val size: Long, val made: Double) {
    companion object {
        /** The video of every print. The same file can print many times, so each video belongs to the last print that began before it. */
        fun of(prints: List<PastPrint>, videos: List<Video>): Map<PastPrint, Video> = videos.sortedBy { it.made }.mapNotNull { video ->
            prints.filter { it.result != PastPrint.Result.RUNNING && video.file.startsWith("timelapse_${it.file.substringAfterLast('/')}_") && it.start < video.made }
                .maxByOrNull { it.start }?.let { it to video } }.toMap()
    }
}

/** One print from the printer's own history. */
internal data class PastPrint(val id: String, val file: String, val result: Result, val start: Double, val seconds: Double,
                              /** The file as it was when it printed. Null when it is gone. */
                              val sent: Sent?, val estimate: Double?, val grams: Double?, val material: String, val colors: List<String>,
                              /** Where the picture inside the file is. */
                              val picture: String?) {
    enum class Result(val text: String) { RUNNING("Printing now"), FINISHED("Finished"), CANCELED("Canceled"), FAILED("Stopped with a problem") }

    /** Why it can't be printed again from here. Null when it can be tried. */
    val refusal get() = when {
        result == Result.RUNNING -> "It is printing right now."
        !JobName.mine(file) -> "Footsy didn’t slice this file, so it can’t check and start it. Use Fluidd or the printer’s screen for this one."
        sent == null -> "The sliced file is no longer on the printer."
        else -> null
    }
}
