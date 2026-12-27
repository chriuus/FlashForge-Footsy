package org.footsy.app

import com.google.gson.JsonParser

/** What the sliced file contains, measured by the engine from its own output. Rows are one-based. */
internal data class SliceReport(
    val seconds: Double, val layers: Int, val toolCommands: Int, val tools: Set<Int>, val heatCommands: Int,
    val uses: List<Use>, val firstRow: Int?, val warnings: List<String>, val outside: Boolean, val collision: Boolean
) {
    data class Use(val row: Int, val grams: Double, val tower: Double, val support: Double)
    val grams get() = uses.sumOf { it.grams }

    val time: String get() {
        val minutes = Math.round(seconds / 60).coerceAtLeast(1)
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }

    companion object {
        fun parse(json: String): SliceReport {
            val o = JsonParser.parseString(json).asJsonObject
            fun double(key: String) = o[key].asDouble.also { require(it.isFinite() && it >= 0) }
            return SliceReport(double("seconds"), o["layers"].asInt, o["tool_commands"].asInt,
                o["tools"].asJsonArray.map { it.asInt }.toSet(), o["heat_commands"].asInt,
                o["filaments"].asJsonArray.map { it.asJsonObject }.map {
                    Use(it["row"].asInt, it["grams"].asDouble, it["tower"].asDouble, it["support"].asDouble)
                },
                o["first_model_row"]?.asInt,
                o["warnings"].asJsonArray.map { it.asString.trim() }.filter { it.isNotEmpty() }.distinct(),
                o["outside"].asBoolean, o["collision"].asBoolean).also { require(it.layers > 0) }
        }
    }
}
