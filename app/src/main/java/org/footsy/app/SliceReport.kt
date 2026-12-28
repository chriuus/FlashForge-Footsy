package org.footsy.app

import com.google.gson.JsonParser

/** What the sliced file contains, measured by the engine from its own output. Rows are one-based. */
internal data class SliceReport(
    val seconds: Double, val layers: Int, val toolCommands: Int, val tools: Set<Int>, val heatCommands: Int,
    val uses: List<Use>, val firstRow: Int?, val warnings: List<String>, val outside: Boolean, val collision: Boolean,
    /** Orca first compared straight outlines and thought something was close. Its comparison of the real paths found nothing. */
    val nested: Boolean = false
) {
    data class Use(val row: Int, val grams: Double, val tower: Double, val support: Double)
    val grams get() = uses.sumOf { it.grams }

    val time: String get() {
        val minutes = Math.round(seconds / 60).coerceAtLeast(1)
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }

    companion object {
        private const val CLOSE = " is too close to others, and collisions may be caused."
        fun parse(json: String): SliceReport {
            val o = JsonParser.parseString(json).asJsonObject
            fun double(key: String) = o[key].asDouble.also { require(it.isFinite() && it >= 0) }
            val collision = o["collision"].asBoolean
            // Orca draws a convex outline around each model, so a part inside the opening of another one looks like a
            // collision. That is only its estimate before slicing. Afterwards it compares the printed paths of every
            // layer, including supports and tower, and that answer counts.
            val lines = o["warnings"].asJsonArray.flatMap { it.asString.lines() }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val (close, warnings) = lines.partition { !collision && it.endsWith(CLOSE) }
            return SliceReport(double("seconds"), o["layers"].asInt, o["tool_commands"].asInt,
                o["tools"].asJsonArray.map { it.asInt }.toSet(), o["heat_commands"].asInt,
                o["filaments"].asJsonArray.map { it.asJsonObject }.map {
                    Use(it["row"].asInt, it["grams"].asDouble, it["tower"].asDouble, it["support"].asDouble)
                },
                o["first_model_row"]?.asInt,
                warnings, o["outside"].asBoolean, collision, close.isNotEmpty()).also { require(it.layers > 0) }
        }
    }
}
