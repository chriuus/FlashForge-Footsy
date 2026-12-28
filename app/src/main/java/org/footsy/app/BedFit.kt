package org.footsy.app

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Brings plates that were laid out for a larger printer onto the 256 mm bed. The author's arrangement stays when it
 * fits as a whole. Otherwise the models are packed again, and those without a place go to additional plates. Models
 * keep their rotation, and models that touch or cover each other stay together. Plates that already fit are not touched.
 */
internal object BedFit {
    private const val BED = 256
    /** Free space between models, and the least that is tried before a plate is split. */
    private val GAPS = listOf(8, 4)
    private const val EDGE = 5
    /** Generous room for a prime tower with its brim. */
    private const val TOWER_X = 52
    private const val TOWER_Y = 56

    fun fit(project: Project, layout: Layout): Project {
        if (project.plates.all { p -> p.printing.all { it.bounds.onBed() } }) return project
        val large = layout.width > BED || layout.depth > BED
        var last = project.plates.maxOf { it.number }
        val extra = mutableListOf<Plate>()
        val plates = project.plates.map { plate ->
            if (plate.printing.all { it.bounds.onBed() }) return@map plate
            val groups = arrange(plate, plate.spools(project).size > 1)
            val idle = plate.objects.filter { !it.on }.onEach { it.move(0f, 0f); it.settle() }
            val numbers = listOf(plate.number) + groups.drop(1).map { ++last }
            val why = if (large) "Laid out for a larger printer. " else "Some of this was outside your bed. "
            val (alone, usual) = numbers.indices.partition { groups[it].any(::tooLarge) }.let { (a, b) -> a.map(numbers::get) to b.map(numbers::get) }
            fun list(n: List<Int>) = if (n.size == 1) "plate ${n[0]}" else "plates ${n.dropLast(1).joinToString()} and ${n.last()}"
            val note = why + (if (usual.size > 1) "It doesn’t fit on one plate, so Footsy spread it over ${list(usual)}." else "Footsy moved it onto your bed.") +
                if (alone.isNotEmpty()) " Parts that don’t fit your bed are on ${list(alone)}." else ""
            groups.mapIndexed { i, group ->
                val objects = if (i == 0) group + idle else group
                Plate(numbers[i], objects, estimateTower(layout, numbers[i], group), plate.from, if (group.any(::tooLarge)) null else note)
                    .also { it.towered = plate.towered }
            }.also { extra.addAll(it.drop(1)) }.first()
        }
        return project.copy(plates = plates + extra.sortedBy { it.number })
    }

    fun tooLarge(p: Placement) = p.bounds.run { r - l > BED || t - b > BED || height > BED }

    /** The turn that makes a model fit when it is [tooLarge] the way it lies, for example a long one across the corners. */
    fun turnToFit(p: Placement): Float? {
        if (p.bounds.height > BED) return null
        fun span(angle: Int) = p.turned(angle.toFloat()).run { maxOf(r - l, t - b) }
        return (1..89).minBy(::span).takeIf { span(it) <= BED - 1 }?.toFloat()
    }

    /** The area under one model at its angle and size. */
    internal class Outline(model: Placement, box: Bounds, pose: Pose) {
        val left = floor(box.l)
        val bottom = floor(box.b)
        val mask = Mask(ceil(box.r - left).toInt().coerceAtLeast(1), ceil(box.t - bottom).toInt().coerceAtLeast(1))
            .also { it.draw(model, left, bottom, box, pose) }
    }
    private fun Placement.cellX() = floor(outline.left + dx + .5f).toInt()
    private fun Placement.cellY() = floor(outline.bottom + dy + .5f).toInt()

    /** Whether two models cover the same area or have less than about 1 mm between them, where they could fuse. */
    fun touch(a: Placement, b: Placement): Boolean {
        val near = a.bounds.run { Bounds(l - 1, this.b - 1, r + 1, t + 1, height) }
        return near.overlaps(b.bounds) && (-1..1).any { y -> (-1..1).any { x ->
            a.outline.mask.meets(b.outline.mask, b.cellX() - a.cellX() + x, b.cellY() - a.cellY() + y) } }
    }

    /** How far a copy of [models] has to move to stand free of [others], as near as possible. */
    fun room(models: List<Placement>, others: List<Placement>): Pair<Float, Float>? {
        val left = floor(models.minOf { it.bounds.l }).toInt()
        val bottom = floor(models.minOf { it.bounds.b }).toInt()
        val width = ceil(models.maxOf { it.bounds.r }).toInt() - left
        val depth = ceil(models.maxOf { it.bounds.t }).toInt() - bottom
        if (width > BED || depth > BED) return null
        val group = Mask(width, depth)
        for (p in models) group.stamp(p.outline.mask, p.cellX() - left, p.cellY() - bottom, 0)
        val ex = minOf(EDGE, (BED - width) / 2)
        val ey = minOf(EDGE, (BED - depth) / 2)
        val places = (ey..BED - depth - ey).flatMap { y -> (ex..BED - width - ex).map { x -> x - left to y - bottom } }
            .sortedWith(compareBy({ (x, y) -> x * x + y * y }, { (x, _) -> -x }, { (_, y) -> -y }))
        return GAPS.firstNotNullOfOrNull { gap ->
            val used = Mask(BED, BED)
            for (p in others) used.stamp(p.outline.mask, p.cellX(), p.cellY(), gap)
            places.firstOrNull { (x, y) -> !used.meets(group, left + x, bottom + y) }
        }?.let { (x, y) -> x.toFloat() to y.toFloat() }
    }

    /** Moves the models and returns them by plate. A model that is larger than the bed gets a plate of its own. */
    private fun arrange(plate: Plate, tower: Boolean): List<List<Placement>> {
        val (large, fitting) = plate.printing.partition(::tooLarge)
        val groups = if (fitting.isEmpty()) emptyList() else if (large.isEmpty() && together(fitting, tower)) listOf(fitting) else {
            val clusters = clusters(fitting)
            GAPS.map { pack(clusters, it, tower) }.minBy { it.size }.map { bin ->
                for ((c, at) in bin) for (p in c.models) { p.dx = at.first - c.left; p.dy = at.second - c.bottom }
                bin.flatMap { it.first.models }.also { together(it, tower) }
            }
        }
        for (p in large) { p.dx = -p.initial.l; p.dy = -p.initial.b }
        return (groups + large.map { listOf(it) }).onEach { g -> g.forEach { it.settle() } }
    }

    /** Moves the models as one, to the middle if possible. False when they or the prime tower have no room. */
    private fun together(models: List<Placement>, tower: Boolean): Boolean {
        val l = models.minOf { it.bounds.l }; val r = models.maxOf { it.bounds.r }
        val b = models.minOf { it.bounds.b }; val t = models.maxOf { it.bounds.t }
        if (r - l > BED || t - b > BED) return false
        fun spots(size: Float): List<Float> {
            val free = BED - size
            val edge = minOf(EDGE.toFloat(), free / 2)
            return listOf(free / 2, edge, free - edge)
        }
        fun shift(x: Float, y: Float) = models.forEach { it.dx += x; it.dy += y }
        for (y in spots(t - b)) for (x in spots(r - l)) {
            shift(x - l, y - b)
            if (!tower || room(models)) return true
            shift(l - x, b - y)
        }
        return false
    }

    private fun room(models: List<Placement>): Boolean {
        val used = Footprint(models)
        return (0..BED - TOWER_Y step 4).any { y -> (0..BED - TOWER_X step 4).any { x ->
            used.clear(x.toDouble(), y.toDouble(), x + TOWER_X.toDouble(), y + TOWER_Y.toDouble()) } }
    }

    /** Models whose outlines share area, for example one that stands on another. */
    private class Cluster(val models: List<Placement>) {
        val left = floor(models.minOf { it.initial.l })
        val bottom = floor(models.minOf { it.initial.b })
        val width = ceil(models.maxOf { it.initial.r } - left).toInt().coerceAtLeast(1)
        val depth = ceil(models.maxOf { it.initial.t } - bottom).toInt().coerceAtLeast(1)
        val mask = Mask(width, depth).also { m -> models.forEach { m.draw(it, left, bottom) } }
        val area = mask.area
        fun touches(o: Cluster) = mask.meets(o.mask, (o.left - left).toInt(), (o.bottom - bottom).toInt())
    }

    private fun clusters(models: List<Placement>): List<Cluster> {
        val out = mutableListOf<Cluster>()
        for (model in models) {
            var next = Cluster(listOf(model))
            while (true) {
                val other = out.firstOrNull { it.touches(next) } ?: break
                out.remove(other)
                next = Cluster(other.models + next.models)
            }
            out.add(next)
        }
        // Too large as a group: the models can only be printed next to each other.
        return out.flatMap { c -> if (c.width <= BED && c.depth <= BED) listOf(c) else c.models.map { Cluster(listOf(it)) } }
            .sortedByDescending { it.area }
    }

    /** Largest first, each on the first plate with a free place. */
    private fun pack(clusters: List<Cluster>, gap: Int, tower: Boolean): List<List<Pair<Cluster, Pair<Int, Int>>>> {
        class Bin(reserve: Boolean) {
            val used = Mask(BED, BED).also { if (reserve) it.fill(BED - TOWER_X, BED - TOWER_Y, BED, BED) }
            val items = mutableListOf<Pair<Cluster, Pair<Int, Int>>>()
            fun add(c: Cluster): Boolean {
                val ex = minOf(EDGE, (BED - c.width) / 2)
                val ey = minOf(EDGE, (BED - c.depth) / 2)
                for (y in ey..BED - c.depth - ey step 2) for (x in ex..BED - c.width - ex step 2) if (!used.meets(c.mask, x, y)) {
                    used.stamp(c.mask, x, y, gap)
                    items.add(c to (x to y))
                    return true
                }
                return false
            }
        }
        val bins = mutableListOf<Bin>()
        for (c in clusters) if (bins.none { it.add(c) }) {
            val fresh = Bin(tower)
            // Alone on a plate there is nothing better than trying. The tower says so when it finds no room.
            if (!fresh.add(c)) Bin(false).let { it.add(c); bins.add(it) } else bins.add(fresh)
        }
        return bins.map { it.items }
    }

    /** Area seen from above in 1 mm cells, 64 cells to a word. Covers at least the real outline. */
    internal class Mask(val width: Int, val depth: Int) {
        private val words = (width + 63) / 64
        private val bits = LongArray(words * depth)
        val area get() = bits.sumOf { it.countOneBits() }

        fun fill(x0: Int, y0: Int, x1: Int, y1: Int) { for (y in y0 until y1) row(y, x0, x1) }
        /** Cells [from] until [to] of one row. Anything outside is cut off. */
        private fun row(y: Int, from: Int, to: Int) {
            if (y !in 0 until depth) return
            var x = from.coerceAtLeast(0)
            val end = to.coerceAtMost(width)
            while (x < end) {
                val n = minOf(64 - x % 64, end - x)
                bits[y * words + x / 64] = bits[y * words + x / 64] or ((if (n == 64) -1L else (1L shl n) - 1) shl (x % 64))
                x += n
            }
        }
        /** 64 cells of a row starting anywhere. */
        private fun at(y: Int, x: Int): Long {
            val w = Math.floorDiv(x, 64)
            val s = Math.floorMod(x, 64)
            fun word(i: Int) = if (i in 0 until words) bits[y * words + i] else 0L
            return if (s == 0) word(w) else (word(w) ushr s) or (word(w + 1) shl (64 - s))
        }

        fun meets(o: Mask, dx: Int, dy: Int): Boolean {
            for (y in maxOf(0, -dy) until minOf(o.depth, depth - dy)) for (w in 0 until o.words) {
                val part = o.bits[y * o.words + w]
                if (part != 0L && part and at(y + dy, dx + w * 64) != 0L) return true
            }
            return false
        }
        /** Adds [o], [gap] cells wider on every side. */
        fun stamp(o: Mask, dx: Int, dy: Int, gap: Int) {
            for (y in 0 until o.depth) {
                var x = 0
                while (x < o.width) {
                    if (o.at(y, x) and 1L == 0L) { x++; continue }
                    var end = x + 1
                    while (end < o.width && o.at(y, end) and 1L != 0L) end++
                    for (r in y - gap..y + gap) row(r + dy, x + dx - gap, end + dx + gap)
                    x = end
                }
            }
        }

        fun draw(model: Placement, left: Float, bottom: Float, box: Bounds? = null, pose: Pose = Pose()) {
            if (model.parts.isEmpty()) with(box ?: model.initial) { fill(floor(l - left).toInt(), floor(b - bottom).toInt(), ceil(r - left).toInt(), ceil(t - bottom).toInt()) }
            for (mesh in model.parts) {
                if (mesh.data.capacity() < 24) {
                    with(box ?: mesh.bounds) { fill(floor(l - left).toInt(), floor(b - bottom).toInt(), ceil(r - left).toInt(), ceil(t - bottom).toInt()) }
                    continue
                }
                val data = mesh.data.duplicate().order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                val v = ShortArray(12)
                val x = FloatArray(3)
                val y = FloatArray(3)
                for (i in 0 until data.limit() / 12) {
                    data.position(i * 12)
                    data.get(v)
                    for (k in 0..2) {
                        val px = v[k * 4] / 64f; val py = v[k * 4 + 1] / 64f
                        x[k] = pose.x(px, py) - left; y[k] = pose.y(px, py) - bottom
                    }
                    triangle(x, y)
                }
            }
        }
        /** Every cell that the triangle touches, so the opening of a frame stays open. */
        private fun triangle(x: FloatArray, y: FloatArray) {
            for (cell in floor(minOf(y[0], y[1], y[2])).toInt()..floor(maxOf(y[0], y[1], y[2])).toInt()) {
                var l = Float.MAX_VALUE
                var r = -Float.MAX_VALUE
                fun reach(at: Float) { l = minOf(l, at); r = maxOf(r, at) }
                for (k in 0..2) {
                    val n = (k + 1) % 3
                    if (y[k] >= cell && y[k] <= cell + 1) reach(x[k])
                    for (line in cell..cell + 1) if ((y[k] < line) != (y[n] < line)) reach(x[k] + (x[n] - x[k]) * (line - y[k]) / (y[n] - y[k]))
                }
                if (l <= r) row(cell, floor(l).toInt(), floor(r).toInt() + 1)
            }
        }
    }
}
