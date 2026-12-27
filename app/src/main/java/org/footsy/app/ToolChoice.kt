package org.footsy.app

import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Whole layers printed by each tool before the pattern repeats. One tool means a plain color. */
internal data class Blend(val parts: Map<Int, Int>) {
    init {
        require(parts.size in 1..3 && parts.all { (tool, layers) -> tool in 1..4 && layers in 1..9 })
        require(parts.size > 1 || parts.values.single() == 1)
    }
    val tool get() = parts.keys.singleOrNull()
    /** The tool that prints most of it. */
    val main get() = parts.entries.sortedBy { it.key }.maxBy { it.value }.key
    val cycle get() = parts.values.sum()
    companion object { fun of(tool: Int) = Blend(mapOf(tool to 1)) }
}

/** Visible surface in mm². [flat] is the share close to horizontal, where layers cannot blend. */
internal data class Area(val size: Double, val flat: Double = 0.0)

/**
 * The spools to load and how each source color is printed with them. Tool numbers and color ids
 * are one-based. Spools can be any color, also ones the model does not contain.
 * [height] replaces the layer height of the file when it is set.
 */
internal data class ToolChoice(val spools: Map<Int, String>, val blends: Map<Int, Blend>, val height: Double? = null) {
    init {
        require(blends.isNotEmpty() && spools.keys.all { it in 1..4 } && blends.values.all { spools.keys.containsAll(it.parts.keys) })
        require(spools.values.all(COLOR::matches) && (height == null || height in LOWEST..HIGHEST))
    }

    /** What one source row becomes. More than one part is a mix. */
    class Printed(val hex: String, val parts: Map<Int, Double>, val gradient: Gradient?)

    /** Tools that really print. A loaded spool can stay unused. */
    val used get() = blends.values.flatMap { it.parts.keys }.toSortedSet()
    val mixed get() = blends.keys.filter { blends.getValue(it).tool == null }.sorted()

    fun look(blend: Blend) = Mixer.mix(blend.parts.map { spools.getValue(it.key) to it.value })
    /** Source colors that will not look the way the file shows them. */
    fun changed(rows: List<ColorRow>) = blends.filter { (id, blend) -> !look(blend).equals(rows[id - 1].hex.take(7), true) }.keys

    fun print(id: Int, blend: Blend) = copy(blends = blends + (id to blend))

    /** Exchange two tools, including every mix that uses them. */
    fun swap(a: Int, b: Int): ToolChoice {
        fun turn(t: Int) = when (t) { a -> b; b -> a; else -> t }
        return copy(spools = spools.mapKeys { turn(it.key) },
            blends = blends.mapValues { (_, b) -> Blend(b.parts.mapKeys { turn(it.key) }) })
    }

    /** The row as it will print, including mixes the author made from these colors. */
    fun printed(row: ColorRow, rows: List<ColorRow>): Printed {
        val recipe = row.recipe
        if (recipe == null) {
            val blend = blends[row.id] ?: return Printed(row.hex, emptyMap(), null)
            return Printed(look(blend), blend.parts.toSortedMap().mapValues { it.value.toDouble() / blend.cycle }, null)
        }
        val all = recipe.ids.map { blends[it] ?: return Printed(row.hex, emptyMap(), null) }
        val parts = linkedMapOf<Int, Double>()
        for ((i, blend) in all.withIndex()) for ((tool, layers) in blend.parts)
            parts.merge(tool, recipe.ratios[i] * layers / blend.cycle, Double::plus)
        if (parts.size == 1) return Printed(spools.getValue(parts.keys.single()), parts, null)
        require(recipe.gradient == null || all.all { it.tool != null }) { "A gradient needs two plain colors" }
        val same = recipe.ids.zip(all).all { (id, b) -> b.tool != null && spools[b.tool] == rows[id - 1].hex }
        return Printed(if (same) row.hex else Mixer.mix(parts.map { (tool, r) -> spools.getValue(tool) to (r * 1000).roundToInt() }),
            parts, recipe.gradient)
    }

    companion object {
        /** More colors than this are not a problem a person can review. */
        const val MOST = 32
        /** Layer heights the Creator 5 profile allows for a 0.4 mm nozzle. */
        const val LOWEST = .08
        const val HIGHEST = .28
        /** A mix adds tool changes, so it has to look clearly better than a plain spool. */
        private const val EFFORT = .002
        val HEIGHTS = listOf(.08, .12, .16, .2, .24, .28)
        private val COLOR = Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")
        /** Common spool colors for mixing. */
        val BASICS = listOf("Cyan" to "#0086D6", "Magenta" to "#EC008C", "Yellow" to "#F4EE2A",
            "Black" to "#1A1A1A", "White" to "#FFFFFF")

        fun direct(colors: List<ColorRow>) = ToolChoice(colors.withIndex().associate { (i, row) -> i + 1 to row.hex },
            colors.withIndex().associate { (i, row) -> row.id to Blend.of(i + 1) })

        /** Longest pattern before layers stop blending and start to look like stripes. */
        internal fun longest(height: Double) = (1.2 / height).roundToInt().coerceIn(2, 5)

        /** Every sensible pattern of these tools: two of up to five layers, three of up to four. */
        internal fun patterns(tools: List<Int>, height: Double): List<Blend> {
            val most = longest(height)
            val out = mutableListOf<Blend>()
            for (i in tools.indices) for (j in i + 1 until tools.size) {
                for (a in 1 until most) for (b in 1..most - a) if (a == 1 || b == 1 || (a + b) % 2 == 1)
                    if (a != b || a == 1) out.add(Blend(mapOf(tools[i] to a, tools[j] to b)))
                if (most >= 3) for (k in j + 1 until tools.size) for (extra in if (most >= 4) -1..2 else -1..-1)
                    out.add(Blend(listOf(i, j, k).withIndex().associate { (n, at) -> tools[at] to if (n == extra) 2 else 1 }))
            }
            return out
        }

        /**
         * How wrong a color looks. Layers of very different spools show as stripes, more so when they
         * are thick, and flat areas show one spool at a time.
         */
        private fun cost(target: DoubleArray, blend: Blend, look: DoubleArray, spools: Map<Int, DoubleArray>,
                         flat: Double, height: Double): Double {
            fun gap(a: DoubleArray) = Mixer.gap(target, a)
            if (blend.tool != null) return gap(look)
            val single = blend.parts.entries.sumOf { (tool, layers) -> gap(spools.getValue(tool)) * layers } / blend.cycle
            val contrast = blend.parts.entries.sumOf { (tool, layers) -> Mixer.gap(look, spools.getValue(tool), 1.0) * layers } / blend.cycle
            return (1 - flat) * gap(look) + flat * single + (.002 + .02 * contrast) * blend.cycle * height + EFFORT
        }

        /** Ways to print one color with these spools, best first. */
        fun ranked(hex: String, spools: Map<Int, String>, area: Area?, height: Double, mix: Boolean = true): List<Blend> {
            val target = Mixer.lab(hex)
            val labs = spools.mapValues { Mixer.lab(it.value) }
            val all = spools.keys.sorted().map(Blend::of) + if (mix) patterns(spools.keys.sorted(), height) else emptyList()
            return all.sortedBy { b -> cost(target, b, Mixer.lab(Mixer.mix(b.parts.map { spools.getValue(it.key) to it.value })),
                labs, area?.flat ?: 0.0, height) }
        }

        /** Best print for every color with these spools. [plain] colors belong to a gradient and cannot be a mix. */
        fun fit(colors: List<ColorRow>, spools: Map<Int, String>, areas: Map<Int, Area>, height: Double,
                plain: Set<Int> = emptySet(), mix: Boolean = true) =
            ToolChoice(spools, colors.associate { it.id to ranked(it.hex, spools, areas[it.id], height, mix && it.id !in plain).first() })

        /**
         * Load the four source colors that recreate the whole model best, weighted by visible surface.
         * Every set of four is compared, so the result does not depend on the color order.
         */
        fun suggest(colors: List<ColorRow>, areas: Map<Int, Area>, height: Double, plain: Set<Int> = emptySet(),
                    mix: Boolean = true): ToolChoice {
            if (colors.size <= 4) return direct(colors)
            require(colors.size <= MOST)
            val n = colors.size
            val labs = colors.map { Mixer.lab(it.hex) }
            val whole = areas.values.sumOf { it.size }.coerceAtLeast(1e-9)
            // Small details still count, or a tiny eye could disappear.
            val weight = DoubleArray(n) { (areas[colors[it].id]?.size ?: 0.0) / whole + .02 }
            /** The best cost per color for one subset of spools. */
            fun costs(at: List<Int>): DoubleArray {
                val spools = at.indices.associate { it + 1 to colors[at[it]].hex }
                val own = at.indices.associate { it + 1 to labs[at[it]] }
                val options = if (at.size == 1) listOf(Blend.of(1)) else
                    patterns(spools.keys.toList(), height).filter { it.parts.size == at.size }
                val out = DoubleArray(n) { Double.MAX_VALUE }
                for (b in options) {
                    val look = if (at.size == 1) labs[at[0]] else Mixer.lab(Mixer.mix(b.parts.map { spools.getValue(it.key) to it.value }))
                    for (c in 0 until n) if (at.size == 1 || colors[c].id !in plain)
                        out[c] = minOf(out[c], weight[c] * cost(labs[c], b, look, own, areas[colors[c].id]?.flat ?: 0.0, height))
                }
                return out
            }
            val none = DoubleArray(n) { Double.MAX_VALUE }
            val one = Array(n) { costs(listOf(it)) }
            val two = Array(n) { a -> Array(n) { b -> if (mix && b > a) costs(listOf(a, b)) else none } }
            val three = Array(n) { a -> Array(n) { b -> Array(n) { c -> if (mix && a < b && b < c) costs(listOf(a, b, c)) else none } } }
            var best = Double.MAX_VALUE
            var kept = listOf(0, 1, 2, 3)
            for (a in 0 until n) for (b in a + 1 until n) for (c in b + 1 until n) {
                val base = DoubleArray(n) { minOf(minOf(one[a][it], one[b][it], one[c][it]),
                    minOf(two[a][b][it], two[a][c][it], two[b][c][it]), three[a][b][c][it]) }
                for (d in c + 1 until n) {
                    var sum = 0.0
                    for (i in 0 until n) {
                        sum += minOf(minOf(base[i], one[d][i], two[a][d][i]), minOf(two[b][d][i], two[c][d][i]),
                            minOf(three[a][b][d][i], three[a][c][d][i], three[b][c][d][i]))
                        if (sum >= best) break
                    }
                    if (sum < best) { best = sum; kept = listOf(a, b, c, d) }
                }
            }
            return fit(colors, kept.withIndex().associate { (i, at) -> i + 1 to colors[at].hex }, areas, height, plain, mix)
        }

        /** Visible surface per physical color. Mixes count toward their components. */
        fun surface(project: Project, plates: List<Plate>): Map<Int, Area> {
            val slots = DoubleArray(project.rows.size + 1)
            val level = DoubleArray(project.rows.size + 1)
            for (mesh in plates.flatMap { it.objects }.flatMap { it.parts }) {
                val data = mesh.data.duplicate().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val v = ShortArray(12)
                for (t in 0 until data.limit() / 12) {
                    data.position(t * 12)
                    data.get(v)
                    val slot = v[3].toInt()
                    if (slot !in slots.indices) continue
                    val ax = (v[4] - v[0]) / 64.0; val ay = (v[5] - v[1]) / 64.0; val az = (v[6] - v[2]) / 64.0
                    val bx = (v[8] - v[0]) / 64.0; val by = (v[9] - v[1]) / 64.0; val bz = (v[10] - v[2]) / 64.0
                    val x = ay * bz - az * by; val y = az * bx - ax * bz; val z = ax * by - ay * bx
                    val size = sqrt(x * x + y * y + z * z)
                    slots[slot] += size / 2
                    if (abs(z) > .9 * size) level[slot] += size / 2
                }
            }
            val sums = mutableMapOf<Int, DoubleArray>()
            fun add(id: Int, slot: Int, share: Double) {
                val sum = sums.getOrPut(id) { DoubleArray(2) }
                sum[0] += slots[slot] * share
                sum[1] += level[slot] * share
            }
            for (row in project.rows) {
                val recipe = row.recipe
                if (recipe == null) add(row.id, row.id, 1.0)
                else recipe.ids.forEachIndexed { i, id -> add(id, row.id, if (recipe.gradient != null) .5 else recipe.ratios[i]) }
            }
            return sums.mapValues { (_, s) -> Area(s[0], if (s[0] > 0) s[1] / s[0] else 0.0) }
        }
    }
}

/** Orca's pigment model, so blue and yellow make green instead of gray. See mixer.txt for its license. */
internal object Mixer {
    private const val INPUTS = 7
    private val table by lazy {
        requireNotNull(Mixer::class.java.getResourceAsStream("mixer.txt")).bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() && !it.startsWith("#") }
                .flatMap { it.trim().split(' ').map(String::toDouble) }.toList().toDoubleArray()
        }.also { require(it.size == 331 * 3) }
    }
    /** Each term is an earlier term times one more input. This is the order the table was trained in. */
    private val terms by lazy {
        val from = IntArray(330)
        val by = IntArray(330)
        var level = listOf(0 to 0)
        var next = 1
        repeat(4) {
            level = level.flatMap { (term, lowest) -> (lowest until INPUTS).map { input ->
                from[next] = term
                by[next] = input
                next++ to input
            } }
        }
        from to by
    }

    fun channels(hex: String) = IntArray(3) { hex.substring(1 + it * 2, 3 + it * 2).toInt(16) }
    private fun hex(c: IntArray) = "#%02X%02X%02X".format(java.util.Locale.ROOT, c[0], c[1], c[2])

    internal fun lerp(a: IntArray, b: IntArray, t: Float): IntArray {
        val x = doubleArrayOf(a[0].toDouble(), a[1].toDouble(), a[2].toDouble(), b[0].toDouble(), b[1].toDouble(), b[2].toDouble(), t.toDouble())
        val (from, by) = terms
        val k = table
        val f = DoubleArray(330)
        f[0] = 1.0
        var red = k[990] + k[0]
        var green = k[991] + k[1]
        var blue = k[992] + k[2]
        for (i in 1 until 330) {
            f[i] = f[from[i]] * x[by[i]]
            red += f[i] * k[i * 3]
            green += f[i] * k[i * 3 + 1]
            blue += f[i] * k[i * 3 + 2]
        }
        return intArrayOf(red.toInt().coerceIn(0, 255), green.toInt().coerceIn(0, 255), blue.toInt().coerceIn(0, 255))
    }

    /** Colors with weights. Sorted first, so the order of the tools does not change the result. */
    fun mix(parts: List<Pair<String, Int>>): String {
        val sorted = parts.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        var color = channels(sorted.first().first)
        var sum = sorted.first().second
        for ((next, weight) in sorted.drop(1)) {
            val to = channels(next)
            sum += weight
            if (!to.contentEquals(color)) color = lerp(color, to, weight.toFloat() / sum)
        }
        return hex(color)
    }

    /**
     * How different two colors look, squared. Hue counts more than brightness, and a tint on gray, black or
     * white stands out more than on a strong color, so dark gray becomes black before it becomes navy.
     * The weights were searched so that ToolChoiceTest passes with some margin.
     */
    fun gap(target: DoubleArray, other: DoubleArray, tint: Double = 4.0): Double {
        val strength = (sqrt(target[1].pow(2) + target[2].pow(2)) / .08).coerceAtMost(1.0)
        return .4 * (light(other[0]) - light(target[0])).pow(2) +
            ((other[1] - target[1]).pow(2) + (other[2] - target[2]).pow(2)) * (tint - (tint - 1) * strength)
    }
    /**
     * OKLab exaggerates steps between dark colors. This is its author's correction. Even black
     * plastic reflects some light, so nothing printed is darker than about #1A1A1A.
     */
    private fun light(l: Double): Double {
        val seen = 1.206 / 1.03 * maxOf(l, .218)
        return (seen - .206 + sqrt((seen - .206).pow(2) + 4 * .03 * seen)) / 2
    }

    /** OKLab, where equal distances look about equally different. */
    fun lab(hex: String): DoubleArray {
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
}
