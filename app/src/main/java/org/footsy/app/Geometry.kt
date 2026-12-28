package org.footsy.app

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

data class Layout(
    val width: Float = 256f, val depth: Float = 256f,
    val towerX: List<Float> = emptyList(), val towerY: List<Float> = emptyList(),
    val towerWidth: Float = 28f, val tower: Boolean = false,
    val layerHeight: Float = .2f, val firstHeight: Float = .2f,
    val walls: WallPlan? = WallPlan()
) {
    companion object {
        fun read(text: String): Layout {
            val fields = mutableMapOf<String, List<String>>()
            val keys = setOf("printable_area", "wipe_tower_x", "wipe_tower_y", "prime_tower_width",
                "enable_prime_tower", "layer_height", "initial_layer_print_height",
                "wall_loops", "outer_wall_line_width", "inner_wall_line_width",
                "initial_layer_line_width", "line_width", "elefant_foot_compensation",
                "only_one_wall_first_layer", "only_one_wall_top", "top_one_wall_type")
            JsonReader(text.reader()).use { reader ->
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (key !in keys) { reader.skipValue(); continue }
                    require(key !in fields)
                    fields[key] = if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                        reader.beginArray()
                        val list = buildList {
                            while (reader.hasNext()) { require(size < 128); add(reader.nextString()) }
                        }
                        reader.endArray()
                        list
                    } else listOf(reader.nextString())
                }
            }
            val points = fields["printable_area"].orEmpty().map { it.split('x').map(String::toFloat) }
            fun axis(i: Int) = if (points.isEmpty()) 256f else {
                require(points.minOf { it[i] } == 0f)
                points.maxOf { it[i] }.also { require(it in 1f..1000f) }
            }
            fun numbers(key: String) = fields[key].orEmpty().map { it.toFloat().also { x -> require(x.isFinite()) } }
            fun spacing(key: String) = fields[key]?.firstOrNull()?.toFloatOrNull()?.takeIf { it in .02f..2f } ?: .2f
            return Layout(axis(0), axis(1), numbers("wipe_tower_x"), numbers("wipe_tower_y"),
                (numbers("prime_tower_width").firstOrNull() ?: 28f).coerceIn(5f, 120f),
                fields["enable_prime_tower"]?.firstOrNull() == "1",
                spacing("layer_height"), spacing("initial_layer_print_height"), WallPlan.read(fields))
        }
    }
}

// Fixed-width preview for a 0.4 mm nozzle. These fallbacks are preview
// dimensions only and never replace a printer or filament profile.
data class WallPlan(val passes: Int = 2, val outer: Float = .42f, val inner: Float = .45f,
                    val first: Float = .50f, val foot: Float = 0f,
                    val oneFirst: Boolean = false, val oneTop: Boolean = false) {
    internal fun insets(layout: Layout, z: Float, top: Float = Float.POSITIVE_INFINITY): FloatArray? {
        val bottom = z < layout.firstHeight
        val outside = if (bottom) first else outer
        val inside = if (bottom) first else inner
        val height = if (bottom) layout.firstHeight else layout.layerHeight
        if (height > min(outside,inside)) return null
        val overlap = height*(1f-PI.toFloat()/4f)
        val start = outside/2f + if (bottom) foot else 0f
        val next = if (bottom) layout.firstHeight + layout.layerHeight*.5f else z+layout.layerHeight
        val count = if ((oneFirst && bottom) || (oneTop && next >= top-.0001f)) 1 else passes
        return FloatArray(count) { i ->
            if (i==0) start else start+(outside+inside)/2f-overlap+(i-1)*(inside-overlap)
        }
    }
    companion object {
        fun read(fields: Map<String,List<String>>): WallPlan? {
            val count = (fields["wall_loops"]?.firstOrNull() ?: "2").toIntOrNull() ?: return null
            val foot = (fields["elefant_foot_compensation"]?.firstOrNull() ?: "0").toFloatOrNull() ?: return null
            if (count !in 1..8 || foot !in 0f..1f) return null
            fun width(key: String, fallback: Float, inherited: Float = fallback): Float? {
                val text = fields[key]?.firstOrNull()?.trim() ?: return fallback
                val n = text.removeSuffix("%").toFloatOrNull() ?: return null
                if (n == 0f) return inherited
                val mm = if (text.endsWith('%')) n*.004f else n
                return mm.takeIf { it in .2f..1f }
            }
            val base = width("line_width",.42f) ?: return null
            val top = fields["top_one_wall_type"]?.firstOrNull()
            return WallPlan(count,width("outer_wall_line_width",base) ?: return null,
                width("inner_wall_line_width",.45f,base) ?: return null,
                width("initial_layer_line_width",.50f,base) ?: return null,foot,
                fields["only_one_wall_first_layer"]?.firstOrNull()=="1",
                fields["only_one_wall_top"]?.firstOrNull()=="1" || top=="all top" || top=="topmost")
        }
    }
}

// Nominal source planes only. Actual slicing can apply adaptive layers or rafts.
internal class SectionPlanes(layout: Layout, height: Float) {
    private val first = layout.firstHeight
    private val step = layout.layerHeight
    private val top = height.coerceAtLeast(0f)
    // Follow Orca's fixed-height rule: stop before the next midpoint reaches
    // the top. Ignore sub-micron floating-point noise near an exact boundary.
    val count = 1 + ceil(((top-first-.0001f)/step - .5f).coerceAtLeast(0f)).toInt()
    fun center(index: Int): Float {
        require(index in 0 until count)
        return if (index == 0) min(first,top)*.5f else first + (index-.5f)*step
    }
}

data class Bounds(val l: Float, val b: Float, val r: Float, val t: Float, val height: Float) {
    fun offset(x: Float, y: Float) = Bounds(l+x,b+y,r+x,t+y,height)
    fun onBed() = l >= 0 && r <= 256 && b >= 0 && t <= 256 && height <= 256
    fun overlaps(o: Bounds) = l < o.r && r > o.l && b < o.t && t > o.b
}

// GPU cache keys must never hash or compare the contents of the vertex buffer.
class Mesh(val data: ByteBuffer, val bounds: Bounds, val colors: Set<Int>, val sourceFaces: Int,
           val floor: Float = 0f, val topology: Topology? = null,
           /** How far a point can be from where the file has it. 0 unless the shape was too detailed for the screen. */
           val coarse: Float = 0f)

class Topology(private val points: ByteBuffer, private val faces: ByteBuffer) {
    internal fun walls(z: Float, offsets: FloatArray, lines: ByteBuffer, stats: IntArray) =
        Geometry.wallPaths(points,faces,z,offsets,lines,stats)
}

// Approximate saved curve knots linearly for display. Preserve tangents for slicing.
internal fun Gradient.weights(): DoubleArray {
    val knots = if (curve.isBlank()) listOf(0.0 to range.first(),1.0 to range.last()) else
        curve.split('|').map {
            val fields = it.split(',')
            require(fields.size == 2 || fields.size == 4)
            fields[0].toDouble() to fields[1].toDouble()
        }
    require(knots.size >= 2 && knots.all { it.first in 0.0..1.0 && it.second in 0.0..1.0 })
    require(knots.zipWithNext().all { (a,b) -> a.first < b.first })
    var i = 0
    return DoubleArray(256) { index ->
        val x = index/255.0
        while (i < knots.lastIndex-1 && x > knots[i+1].first) i++
        val (x0,y0) = knots[i]
        val (x1,y1) = knots[i+1]
        y0 + (y1-y0)*((x-x0)/(x1-x0)).coerceIn(0.0,1.0)
    }
}
/** Where a model came from in the file: its build item and every mesh resource it needs. */
class Source(val obj: Int, val instance: Int, val resources: Map<String, Set<Int>>)

/** Turned by an angle, scaled by [size] and moved to [x], [y]. [a] and [b] are cosine and sine times the size. */
internal class Pose(val a: Float = 1f, val b: Float = 0f, val x: Float = 0f, val y: Float = 0f, val size: Float = 1f) {
    fun x(px: Float, py: Float) = a*px - b*py + x
    fun y(px: Float, py: Float) = b*px + a*py + y
}

/** The outline of a model from above as a few points, so its box is known at any angle without reading the mesh again. */
internal class Form(private val parts: List<Mesh>, private val initial: Bounds) {
    private val corners: FloatArray by lazy {
        if (parts.isEmpty() || parts.any { it.data.capacity() < 24 }) with(initial) { floatArrayOf(l,b,r,b,r,t,l,t) } else {
            // The mesh is stored in steps of 1/64 mm. Only the outermost points of every step can be corners.
            val low = IntArray(65536) { Int.MAX_VALUE }
            val high = IntArray(65536) { Int.MIN_VALUE }
            for (part in parts) {
                val data = part.data.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
                for (i in 0 until data.limit()/4) {
                    val x = data[i*4].toInt(); val y = data[i*4+1]+32768
                    if (x < low[y]) low[y] = x
                    if (x > high[y]) high[y] = x
                }
            }
            val points = (0..65535).filter { low[it] <= high[it] }
            fun side(x: IntArray, way: Int): List<Pair<Long,Long>> {
                val out = mutableListOf<Pair<Long,Long>>()
                for (y in points) {
                    val p = x[y].toLong() to y-32768L
                    while (out.size > 1) {
                        val (ax,ay) = out[out.size-2]; val (bx,by) = out.last()
                        if (((bx-ax)*(p.second-ay) - (by-ay)*(p.first-ax))*way > 0) break
                        out.removeAt(out.lastIndex)
                    }
                    out.add(p)
                }
                return out
            }
            (side(low,-1)+side(high,1)).flatMap { listOf(it.first/64f,it.second/64f) }.toFloatArray()
        }
    }

    /** The box around the model at another angle and size, around the middle of its first box. */
    fun box(turn: Float, size: Float): Bounds {
        val x = (initial.l+initial.r)/2; val y = (initial.b+initial.t)/2
        if (turn == 0f) return Bounds(x+(initial.l-x)*size,y+(initial.b-y)*size,x+(initial.r-x)*size,y+(initial.t-y)*size,initial.height*size)
        val angle = Math.toRadians(turn.toDouble())
        val c = cos(angle)*size; val s = sin(angle)*size
        var l = 1e9; var r = -1e9; var b = 1e9; var t = -1e9
        for (i in corners.indices step 2) {
            val px = corners[i].toDouble()-x; val py = corners[i+1].toDouble()-y
            val u = c*px - s*py; val v = s*px + c*py
            l = min(l,u); r = max(r,u); b = min(b,v); t = max(t,v)
        }
        val spare = (parts.maxOfOrNull { it.coarse } ?: 0f)*size
        l -= spare; r += spare; b -= spare; t += spare
        return Bounds((x+l).toFloat(),(y+b).toFloat(),(x+r).toFloat(),(y+t).toFloat(),initial.height*size)
    }
}

/** A model on the plate. [original] is the model in the file when Footsy made this copy. */
class Placement internal constructor(val parts: List<Mesh>, val initial: Bounds, val tower: Boolean = false,
                internal val source: Source? = null, private val printed: Boolean = true,
                internal val original: Placement? = null, private val form: Form = Form(parts,initial)) {
    var dx = 0f
        internal set
    var dy = 0f
        internal set
    /** Degrees to the left, seen from above, around the middle of the model. */
    var turn = 0f
        internal set
    /** Compared to the file. The bottom stays on the bed. */
    var size = 1f
        internal set
    /** Models that are off stay on the plate but are left out of copies and slices. */
    var on = printed
        internal set
    /** A copy that was taken away again. It stays known, so that this can be undone. */
    internal var gone = false
    internal val middleX = (initial.l+initial.r)/2
    internal val middleY = (initial.b+initial.t)/2
    /** The box without the move. */
    private var shape = initial
    private var shaped = 0f to 1f
    private fun shape(): Bounds {
        if (shaped.first != turn || shaped.second != size) {
            shape = if (turn == 0f && size == 1f) initial else form.box(turn,size)
            shaped = turn to size
            drawn = null
        }
        return shape
    }
    val bounds get() = shape().offset(dx,dy)
    /** The box after turning this model by [degrees] more. */
    internal fun turned(degrees: Float) = form.box(turn+degrees,size)
    internal val pose get() = pose(dx,dy)
    private fun pose(x: Float, y: Float): Pose {
        if (turn == 0f && size == 1f) return Pose(x = x, y = y)
        val angle = Math.toRadians(turn.toDouble())
        val a = cos(angle)*size; val b = sin(angle)*size
        return Pose(a.toFloat(),b.toFloat(),(middleX-a*middleX+b*middleY+x).toFloat(),(middleY-b*middleX-a*middleY+y).toFloat(),size)
    }
    private var drawn: BedFit.Outline? = null
    /** The area it covers, without the move. */
    internal val outline: BedFit.Outline get() {
        val box = shape()
        return drawn ?: BedFit.Outline(this,box,pose(0f,0f)).also { drawn = it }
    }
    fun move(x: Float, y: Float) {
        val box = shape()
        dx = if (box.r-box.l <= 256) (dx+x).coerceIn(-box.l,256-box.r) else dx
        dy = if (box.t-box.b <= 256) (dy+y).coerceIn(-box.b,256-box.t) else dy
    }
    /** Where it starts. Not zero when Footsy had to bring the layout onto the bed. */
    private var homeX = 0f
    private var homeY = 0f
    internal fun settle() { homeX = dx; homeY = dy }
    /** Not the way the file was opened any more. */
    val changed get() = original != null || dx != homeX || dy != homeY || turn != 0f || size != 1f || on != printed
    internal fun reset() { dx = homeX; dy = homeY; turn = 0f; size = 1f; on = printed; gone = original != null }
    private fun like(other: Placement) { dx = other.dx; dy = other.dy; turn = other.turn; size = other.size; on = other.on; gone = other.gone }
    /** The same model in a private plate. */
    internal fun copy(of: Placement? = null) = Placement(parts,initial,tower,source,printed,of,form).also {
        it.dx = homeX; it.dy = homeY; it.settle()
        it.like(this)
    }
    /** Another one of this model for the same plate. */
    internal fun duplicate(x: Float, y: Float) = Placement(parts,initial,false,source,true,original ?: this,form).also {
        it.like(this)
        it.dx += x; it.dy += y
    }
}

/** Every edit on one plate as plain values, for undo and to recognize an outdated slice. */
internal data class Arrangement(val models: List<Place?>, val tower: Place?) {
    /** [of] is the model that this is a copy of. */
    data class Place(val dx: Float, val dy: Float, val on: Boolean = true, val turn: Float = 0f, val size: Float = 1f, val of: Int? = null)
}

/** [from] is the plate in the file. Several plates can come from one when it did not fit, which [note] explains. */
class Plate(val number: Int, models: List<Placement>, private val estimate: Placement?,
            internal val from: Int = number, internal val note: String? = null) {
    /** The models of the file, then every copy that was made here. */
    private val all = models.toMutableList()
    val objects: List<Placement> get() = all.filter { !it.gone }
    /** A plate that prints with one tool has no tower. */
    internal var towered = true
    val tower get() = estimate?.takeIf { towered }
    var showTower = estimate != null
    val visible get() = tower?.takeIf { showTower }?.let { objects + it } ?: objects
    val printing get() = objects.filter { it.on }
    /** Which models print, no matter where or how often. Colors depend on nothing else. */
    internal val content get() = printing.map { it.parts }.toSet()
    val colors get() = printing.flatMap { it.parts }.flatMap { it.colors }.toSortedSet()
    fun spools(project: Project) = colors.flatMap { id ->
        project.rows[id-1].recipe?.ids ?: listOf(id)
    }.toSortedSet()
    fun warning(): String? {
        val items = visible.filter { it.on }
        if (objects.none { it.on }) return "Everything on this plate is turned off"
        if (items.any { !it.bounds.onBed() }) return "Something is outside the printable area"
        // The author's own spacing is trusted until something moves, and a copy finds a free place for the tower.
        fun moved(p: Placement) = p.changed
        if (items.indices.any { i -> (0 until i).any { (moved(items[it]) || moved(items[i])) && BedFit.touch(items[it],items[i]) } })
            return "Models may be too close together"
        return null
    }

    internal fun arrangement(): Arrangement {
        fun place(p: Placement) = Arrangement.Place(p.dx,p.dy,p.on,p.turn,p.size,p.original?.let(all::indexOf))
        return Arrangement(all.map { p -> if (p.gone) null else place(p) }.dropLastWhile { it == null },tower?.let(::place))
    }
    private fun apply(state: Arrangement) {
        fun put(p: Placement, to: Arrangement.Place) { p.dx = to.dx; p.dy = to.dy; p.on = to.on; p.turn = to.turn; p.size = to.size }
        all.forEachIndexed { i,p -> state.models.getOrNull(i).let { to -> p.gone = to == null; if (to != null) put(p,to) } }
        state.tower?.let { to -> estimate?.let { put(it,to) } }
    }
    /** A private copy for a background job, so later edits cannot change work in progress. */
    internal fun frozen() = Plate(number,mutableMapOf<Placement,Placement>().let { twins ->
        all.map { p -> p.copy(p.original?.let(twins::get)).also { twins[p] = it } } },estimate?.copy(),from,note).also { it.towered = towered; it.showTower = showTower }

    private val undone = ArrayDeque<Arrangement>()
    private val done = ArrayDeque<Arrangement>()
    val canUndo get() = done.isNotEmpty()
    val canRedo get() = undone.isNotEmpty()
    /** Run one edit as a single undo step. An edit that changes nothing is not a step. */
    internal fun edit(change: () -> Unit) {
        val before = arrangement()
        change()
        record(before)
    }
    internal fun record(before: Arrangement) {
        if (arrangement() == before) return
        done.addLast(before)
        if (done.size > 100) done.removeFirst()
        undone.clear()
    }
    fun undo() { done.removeLastOrNull()?.let { undone.addLast(arrangement()); apply(it) } }
    fun redo() { undone.removeLastOrNull()?.let { done.addLast(arrangement()); apply(it) } }
    fun reset() {
        edit { all.forEach { it.reset() }; estimate?.reset() }
        showTower = estimate != null
    }

    /** Put [items] at an offset from where [from] had them. The group keeps its shape at the edge of the bed. */
    internal fun drag(items: Set<Placement>, from: Arrangement, x: Float, y: Float) {
        apply(from)
        if (items.isEmpty()) return
        val boxes = items.map { it.bounds }
        fun limit(way: Float, low: Float, high: Float) = if (low <= high) way.coerceIn(low,high) else 0f
        val dx = limit(x,boxes.maxOf { -it.l },boxes.minOf { 256-it.r })
        val dy = limit(y,boxes.maxOf { -it.b },boxes.minOf { 256-it.t })
        items.forEach { it.dx += dx; it.dy += dy }
    }

    /** Runs [change] with the common middle of [items], and brings them back onto the bed where that is possible. */
    private fun around(items: Set<Placement>, change: (Placement, Float, Float) -> Unit) {
        val x = items.map { it.middleX+it.dx }.average().toFloat()
        val y = items.map { it.middleY+it.dy }.average().toFloat()
        items.forEach { change(it,x,y) }
        drag(items,arrangement(),0f,0f)
    }
    /** Turns [items] to the left as one group. */
    internal fun turn(items: Set<Placement>, degrees: Float) = around(items) { p,x,y ->
        val angle = Math.toRadians(degrees.toDouble())
        val px = p.middleX+p.dx-x; val py = p.middleY+p.dy-y
        p.dx = (x+cos(angle)*px-sin(angle)*py-p.middleX).toFloat()
        p.dy = (y+sin(angle)*px+cos(angle)*py-p.middleY).toFloat()
        p.turn = (((p.turn+degrees)*100).roundToInt()/100f).mod(360f)
    }
    /** Makes [items] larger or smaller as one group, up to the size of the bed. Returns whether that limit was reached. */
    internal fun resize(items: Set<Placement>, factor: Float): Boolean {
        val boxes = items.map { it.bounds }
        val span = maxOf(boxes.maxOf { it.r }-boxes.minOf { it.l },boxes.maxOf { it.t }-boxes.minOf { it.b },boxes.maxOf { it.height })
        val most = (256/span*.9999f).coerceAtLeast(1f)
        val by = factor.coerceAtMost(most).coerceAtLeast(items.maxOf { SMALLEST/it.size }.coerceAtMost(1f))
        around(items) { p,x,y ->
            p.dx = x+(p.middleX+p.dx-x)*by-p.middleX
            p.dy = y+(p.middleY+p.dy-y)*by-p.middleY
            p.size = (p.size*by*1e5f).roundToInt()/1e5f
        }
        return factor > most
    }
    /** Puts a model that has the plate for itself in the middle of the bed. */
    internal fun center(item: Placement) {
        if (printing.singleOrNull() !== item) return
        val box = item.bounds
        if (box.onBed()) item.move(128-(box.l+box.r)/2,128-(box.b+box.t)/2)
    }
    /** Puts a copy of [items] on the nearest free place. Null when there is none. */
    internal fun duplicate(items: Set<Placement>): Set<Placement>? {
        if (objects.size+items.size > MOST) return null
        val models = objects.filter { it in items }
        val (x,y) = BedFit.room(models,(printing+models).distinct()+listOfNotNull(tower)) ?: return null
        return models.map { it.duplicate(x,y) }.also(all::addAll).toSet()
    }
    private companion object {
        const val SMALLEST = .05f
        const val MOST = 100
    }
}

// The exact depth, brim and clearances are available only after slicing.
internal fun estimateTower(layout: Layout, number: Int, objects: List<Placement>): Placement {
    val width = layout.towerWidth
    val h = objects.maxOf { it.bounds.height }.coerceIn(1f,256f)
    fun box(x: Float,y: Float) = Bounds(x,y,x+width,y+32,h)
    fun fits(b: Bounds): Boolean {
        val brim = Bounds(b.l-5,b.b-5,b.r+5,b.t+5,h)
        return brim.onBed() && objects.none { brim.overlaps(it.bounds) }
    }
    val source = box(layout.towerX.getOrNull(number-1) ?: (248f-width),
        layout.towerY.getOrNull(number-1) ?: 8f)
    if (fits(source)) return Placement(emptyList(),source,true)
    for (y in 216 downTo 8 step 8) for (x in 8..240 step 8) {
        val candidate = box(x.toFloat(),y.toFloat())
        if (fits(candidate)) return Placement(emptyList(),candidate,true)
    }
    return Placement(emptyList(),box(8f,8f),true)
}

internal class Transform(raw: String?) {
    private val m = (raw ?: "1 0 0 0 1 0 0 0 1 0 0 0").trim().split(Regex("\\s+")).map { it.toFloat() }
    init { require(m.size == 12 && m.all { it.isFinite() }) }
    fun apply(v: FloatArray, i: Int) {
        val x = v[i]; val y = v[i+1]; val z = v[i+2]
        for (a in 0..2) v[i+a] = m[a]*x + m[a+3]*y + m[a+6]*z + m[a+9]
    }
}

internal object Geometry {
    init { System.loadLibrary("footsy") }
    /** How many triangles the painted faces are split into. */
    external fun count(faces: ByteBuffer, paint: ByteBuffer): Int
    /** Surface in square millimeters. */
    external fun area(xyz: ByteBuffer, faces: ByteBuffer): Float
    /** Writes at most [limit] triangles. Points in the same cube of [cell] mm become one. 0 keeps all of them. */
    external fun expand(xyz: ByteBuffer, faces: ByteBuffer, paint: ByteBuffer, base: Int,
                        usage: IntArray, limit: Int, cell: Float, destination: ByteBuffer): Int
    external fun section(input: ByteBuffer, height: Float, lines: ByteBuffer): Int
    external fun wallPaths(points: ByteBuffer, faces: ByteBuffer, height: Float, offsets: FloatArray,
                           lines: ByteBuffer, stats: IntArray): Int
}

internal class RawMesh(private val storage: MeshStorage = MeshStorage(null)) {
    private var vertices = storage.allocate(384)
    private var faces = storage.allocate(512)
    private var paint = storage.allocate(128)
    val vertexCount get() = vertices.position()/12
    val topologyBytes get() = vertices.position()+faces.position()
    val canSection get() = vertexCount <= 750_000 && faces.position()/16 <= 1_200_000

    private fun grow(old: ByteBuffer, bytes: Int): ByteBuffer {
        val next = storage.allocate(max(old.position()+bytes,old.capacity()*2))
        old.flip()
        next.put(old)
        return next
    }
    fun vertex(x: Float, y: Float, z: Float) {
        if (vertices.remaining() < 12) vertices = grow(vertices,12)
        vertices.putFloat(x).putFloat(y).putFloat(z)
    }
    private fun face(a: Int, b: Int, c: Int) {
        if (faces.remaining() < 16) faces = grow(faces,16)
        faces.putInt(a).putInt(b).putInt(c).putInt(paint.position())
    }
    fun face(a: Int, b: Int, c: Int, code: String) {
        if (paint.remaining() < code.length) paint = grow(paint,code.length)
        for (digit in code) paint.put(digit.digitToInt(16).toByte())
        face(a,b,c)
    }
    /** The paint is attribute [at] of [from], with [size] digits. */
    fun face(a: Int, b: Int, c: Int, from: ModelXml.Fields, at: Int, size: Int) {
        if (paint.remaining() < size) paint = grow(paint,size)
        for (i in 0 until size) paint.put(from.digit(at,i).toByte())
        face(a,b,c)
    }
    private fun written(buf: ByteBuffer): ByteBuffer {
        val view = buf.duplicate()
        view.flip()
        return view.slice().order(ByteOrder.nativeOrder())
    }
    /** Every triangle after splitting the painted ones. */
    val triangles by lazy {
        require(vertexCount > 0 && faces.position() > 0)
        Geometry.count(written(faces),written(paint)).also { require(it > 0) }
    }

    /** At most [budget] triangles. With more in the file, close points become one. */
    fun build(chain: List<Transform>, x: Float, y: Float, base: Int, count: Int, budget: Int,
              keepTopology: Boolean = true): Mesh {
        require(vertexCount > 0 && faces.position() > 0)
        val xyz = storage.allocate(vertices.position())
        val v = FloatArray(3)
        var l = Float.MAX_VALUE; var r = -l; var b = l; var t = -l; var h = -l
        var floor = l
        for (i in 0 until vertices.position() step 12) {
            for (j in 0..2) v[j] = vertices.getFloat(i+4*j)
            for (j in chain.indices.reversed()) chain[j].apply(v,0)
            v[0] -= x; v[1] -= y
            xyz.putFloat(v[0]).putFloat(v[1]).putFloat(v[2])
            l = min(l,v[0]); r = max(r,v[0]); b = min(b,v[1]); t = max(t,v[1])
            h = max(h,v[2]); floor = min(floor,v[2])
        }
        xyz.flip()
        val used = IntArray(count+1)
        val ids = written(faces)
        val codes = written(paint)
        var cell = 0f
        var data = storage.allocate(min(triangles,budget)*24)
        var n = if (triangles <= budget) Geometry.expand(xyz,ids,codes,base,used,budget,0f,data) else {
            // About two triangles for every square of the surface. Curved and rough surfaces need a few tries.
            cell = sqrt(2*Geometry.area(xyz,ids)/budget).coerceIn(.03f,8f)
            var n = -2
            while (n == -2 && cell < 16f) {
                n = Geometry.expand(xyz,ids,codes,base,used,budget,cell,data)
                if (n == -2) cell *= 1.2f
            }
            n
        }
        if (n == -2) throw PreviewLimit("This model is too detailed for Footsy to show on this phone. If the page has another print file, try that one.")
        // Smaller than one cube. A single point keeps its place in the list of shapes.
        if (n == 0) { for (at in 6 until 24 step 8) data.putShort(at,base.toShort()); n = 1 }
        require(n in 1..budget)
        if (n*24 < data.capacity()) {
            // Everything that reads the mesh goes by the size of the buffer.
            data.limit(n*24)
            data = data.slice().order(ByteOrder.nativeOrder())
        }
        return Mesh(data, Bounds(l,b,r,t,h), used.indices.filter { used[it]!=0 }.toSet(), ids.capacity()/16,floor,
            if (keepTopology) Topology(xyz,ids) else null,cell)
    }
}
