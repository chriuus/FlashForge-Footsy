package org.footsy.app

import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * The tool that prints each source color. Colors on the same tool print in that tool's lead color,
 * which is the spool to load. Tool numbers and color ids are one-based.
 */
internal data class ToolChoice(val tools: Map<Int, Int>, val leads: Map<Int, Int>) {
    init {
        require(tools.isNotEmpty() && tools.values.all { it in 1..4 })
        require(leads.keys == tools.values.toSet() && leads.all { (tool, id) -> tools[id] == tool })
    }

    /** The source color that is really printed. Colors outside this selection stay as they are. */
    fun printed(id: Int) = tools[id]?.let(leads::getValue) ?: id
    val merged get() = tools.keys.filter { printed(it) != it }.sorted()

    /** Print [id] on [tool]. An occupied tool keeps its color. A lead leaves its followers a new lead. */
    fun share(id: Int, tool: Int): ToolChoice {
        val next = tools + (id to tool)
        return ToolChoice(next, next.values.toSet().associateWith { t ->
            leads[t]?.takeIf { next[it] == t } ?: next.filterValues { it == t }.keys.min()
        })
    }

    /** Move everything on the tool of [id] to [tool], and the other way around. */
    fun swap(id: Int, tool: Int): ToolChoice {
        val from = tools.getValue(id)
        fun turn(t: Int) = when (t) { from -> tool; tool -> from; else -> t }
        return ToolChoice(tools.mapValues { turn(it.value) }, leads.mapKeys { turn(it.key) })
    }

    fun lead(id: Int) = copy(leads = leads + (tools.getValue(id) to id))

    /** The row as it will print. A mix that loses its second color becomes a plain color. */
    fun apply(row: ColorRow, rows: List<ColorRow>): ColorRow {
        val recipe = row.recipe ?: return row.copy(hex = rows[printed(row.id) - 1].hex)
        val ids = recipe.ids.map(::printed)
        if (ids == recipe.ids) return row
        val kept = ids.distinct()
        if (kept.size == 1) return row.copy(hex = rows[kept[0] - 1].hex, recipe = null)
        // Gradients always have two components, so only fixed ratios can be combined here.
        val ratios = kept.map { id -> ids.indices.filter { ids[it] == id }.sumOf { recipe.ratios[it] } }
        return row.copy(hex = blend(kept.map { rows[it - 1].hex }, ratios), recipe = recipe.copy(ids = kept, ratios = ratios))
    }

    companion object {
        /** More colors than this are not a merging problem a person can review. */
        const val MOST = 32

        fun direct(ids: List<Int>) = ToolChoice(ids.withIndex().associate { (i, id) -> id to i + 1 },
            ids.withIndex().associate { (i, id) -> i + 1 to id })

        private fun channels(hex: String) = (1..5 step 2).map { hex.substring(it, it + 2).toInt(16) }
        private fun blend(hexes: List<String>, ratios: List<Double>) = "#" + (0..2).joinToString("") { c ->
            (hexes.indices.sumOf { channels(hexes[it])[c] * ratios[it] } / ratios.sum()).roundToInt().coerceIn(0, 255)
                .toString(16).padStart(2, '0')
        }

        /** OKLab, where equal distances look about equally different. */
        internal fun lab(hex: String): DoubleArray {
            val (r, g, b) = channels(hex).map { v ->
                (v / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
            }
            val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
            val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
            val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
            return doubleArrayOf(.2104542553 * l + .7936177850 * m - .0040720468 * s,
                1.9779984951 * l - 2.4285922050 * m + .4505937099 * s,
                .0259040371 * l + .7827717662 * m - .8086757660 * s)
        }

        /**
         * Keep the four colors that change the model least, weighted by visible surface.
         * Every combination is compared, so the result does not depend on the color order.
         */
        fun suggest(colors: List<ColorRow>, surface: Map<Int, Double>): ToolChoice {
            if (colors.size <= 4) return direct(colors.map { it.id })
            require(colors.size <= MOST)
            val n = colors.size
            val labs = colors.map { lab(it.hex) }
            val whole = surface.values.sum().coerceAtLeast(1e-9)
            val cost = Array(n) { i ->
                // Small details still count, or a tiny eye could disappear.
                val weight = (surface[colors[i].id] ?: 0.0) / whole + .02
                DoubleArray(n) { j -> weight * (0..2).sumOf { (labs[i][it] - labs[j][it]).pow(2) } }
            }
            var best = Double.MAX_VALUE
            var kept = listOf(0, 1, 2, 3)
            for (a in 0 until n) for (b in a + 1 until n) for (c in b + 1 until n) for (d in c + 1 until n) {
                var sum = 0.0
                for (row in cost) {
                    sum += minOf(row[a], row[b], row[c], row[d])
                    if (sum >= best) break
                }
                if (sum < best) { best = sum; kept = listOf(a, b, c, d) }
            }
            return ToolChoice(colors.indices.associate { i -> colors[i].id to
                (kept.indexOf(i).takeIf { it >= 0 } ?: (0..3).minBy { cost[i][kept[it]] }) + 1 },
                kept.withIndex().associate { (i, at) -> i + 1 to colors[at].id })
        }

        /** Visible surface per physical color in mm². Mixes count toward their components. */
        fun surface(project: Project, plates: List<Plate>): Map<Int, Double> {
            val slots = DoubleArray(project.rows.size + 1)
            for (mesh in plates.flatMap { it.objects }.flatMap { it.parts }) {
                val data = mesh.data.duplicate().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val v = ShortArray(12)
                for (t in 0 until data.limit() / 12) {
                    data.position(t * 12)
                    data.get(v)
                    fun edge(to: Int, axis: Int) = (v[to * 4 + axis] - v[axis]) / 64.0
                    val x = edge(1, 1) * edge(2, 2) - edge(1, 2) * edge(2, 1)
                    val y = edge(1, 2) * edge(2, 0) - edge(1, 0) * edge(2, 2)
                    val z = edge(1, 0) * edge(2, 1) - edge(1, 1) * edge(2, 0)
                    val slot = v[3].toInt()
                    if (slot in slots.indices) slots[slot] += Math.sqrt(x * x + y * y + z * z) / 2
                }
            }
            val out = mutableMapOf<Int, Double>()
            for (row in project.rows) {
                val recipe = row.recipe
                if (recipe == null) out.merge(row.id, slots[row.id], Double::plus)
                else recipe.ids.forEachIndexed { i, id ->
                    out.merge(id, slots[row.id] * if (recipe.gradient != null) .5 else recipe.ratios[i], Double::plus)
                }
            }
            return out
        }
    }
}
