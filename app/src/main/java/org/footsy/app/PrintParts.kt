package org.footsy.app

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Locale

/** The parts of the running print, as the printer reports them. Klipper writes every name in capitals. */
internal data class PrintParts(val state: PrinterStatus.State, val file: String, val layer: Int, val parts: List<Part>,
                               val skipped: Set<String>, val now: String?) {
    class Part(val name: String, val center: Pair<Float, Float>, val outline: List<Pair<Float, Float>>) {
        fun away(x: Float, y: Float) = kotlin.math.hypot(center.first - x, center.second - y)
        fun covers(x: Float, y: Float): Boolean {
            var inside = false
            for (i in outline.indices) {
                val (ax, ay) = outline[i]
                val (bx, by) = outline[(i + 1) % outline.size]
                if ((ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax) inside = !inside
            }
            return inside
        }
    }

    /**
     * Why [name] can not be skipped now. Null when it can.
     *
     * Klipper leaves out every move while a skipped part is its turn, whoever asked for the move. So nothing but printing
     * may happen there: no tool change (see [Record.fixed]), no return after a pause and nothing of the start sequence.
     */
    fun refusal(name: String, record: Record): String? = when {
        file != record.sent.name -> "The printer is printing something else now."
        state == PrinterStatus.State.PAUSED -> "Resume the print first. A part can only be skipped while the printer is printing."
        state != PrinterStatus.State.PRINTING -> "The printer is not printing now."
        layer < 1 -> "The first layer has not started yet. Try again in a moment."
        parts.map { it.name }.toSet() != record.parts.map(::key).toSet() -> "The printer reports other parts than this file has, so Footsy won’t skip any."
        parts.none { it.name == key(name) } -> "The printer doesn’t know this part."
        key(name) in skipped -> "This part is already skipped."
        key(name) in record.fixed.map(::key) -> "The printer changes tools during this part. Skipping it could disturb the tool change, so Footsy leaves it alone."
        parts.count { it.name !in skipped } < 2 -> "This is the last part. Cancel the print instead."
        else -> null
    }

    /** What Footsy learned about a file when it checked every line of it. [fixed] are the parts that must not be skipped. */
    data class Record(val sent: Sent, val parts: List<String>, val fixed: Set<String>,
                      /** Needed to print it again. Files from before version 0.11 are read back from the printer for this. */
                      val made: SlicedFor? = null,
                      /** The model it came from, if this phone sliced it. See [Recents]. */
                      val model: String? = null) {
        /** Names for people, with a number where several parts have the same one. */
        val titles: List<String> get() {
            val plain = parts.map { it.replace(Regex("(?i)(\\.(stl|step|stp|obj|3mf))?(^|_)id_\\d+_copy_\\d+$"), "").replace('_', ' ').trim().ifEmpty { "Part" } }
            return plain.mapIndexed { i, name -> if (plain.count { it == name } < 2) name else "$name (${plain.take(i + 1).count { it == name }})" }
        }
    }

    companion object {
        val NAME = Regex("[A-Za-z0-9_.-]{1,120}")
        fun key(name: String) = name.uppercase(Locale.ROOT)
        private const val KEPT = 60

        /** Newest first. */
        fun write(records: List<Record>): String = JsonArray().apply {
            for (r in records.take(KEPT)) add(JsonObject().apply {
                addProperty("name", r.sent.name); addProperty("size", r.sent.size); addProperty("modified", r.sent.modified)
                add("parts", JsonArray().apply { r.parts.forEach(::add) })
                add("fixed", JsonArray().apply { r.fixed.forEach(::add) })
                r.made?.let { add("made", it.write()) }
                r.model?.let { addProperty("model", it) }
            })
        }.toString()

        fun read(text: String?): List<Record> = runCatching {
            JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }.map { o ->
                Record(Sent(o["name"].asString, o["size"].asLong, o["modified"].asDouble),
                    o["parts"].asJsonArray.map { it.asString }, o["fixed"].asJsonArray.map { it.asString }.toSet(),
                    SlicedFor.read(o["made"]?.takeIf { it.isJsonObject }?.asJsonObject), o["model"]?.asString)
            }
        }.getOrDefault(emptyList())
    }
}
