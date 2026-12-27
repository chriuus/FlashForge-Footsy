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
           val floor: Float = 0f, val topology: Topology? = null)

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
class Placement(val parts: List<Mesh>, val initial: Bounds, val tower: Boolean = false) {
    var dx = 0f
    var dy = 0f
    val bounds get() = initial.offset(dx,dy)
    fun move(x: Float, y: Float) {
        dx = if (initial.r-initial.l <= 256) (dx+x).coerceIn(-initial.l,256-initial.r) else dx
        dy = if (initial.t-initial.b <= 256) (dy+y).coerceIn(-initial.b,256-initial.t) else dy
    }
}

class Plate(val number: Int, val objects: List<Placement>, tower: Placement?) {
    var tower = tower
        internal set(value) { field = value; showTower = value != null }
    internal var selection: PlateSelection? = null
    var showTower = tower != null
    val visible get() = tower?.takeIf { showTower }?.let { objects + it } ?: objects
    val colors = objects.flatMap { it.parts }.flatMap { it.colors }.toSortedSet()
    fun spools(project: Project) = colors.flatMap { id ->
        project.rows[id-1].recipe?.ids ?: listOf(id)
    }.toSortedSet()
    fun warning(): String? {
        val items = visible.map { it.bounds }
        if (items.any { !it.onBed() }) return "Outside the 256 mm build volume"
        if (items.indices.any { i -> (0 until i).any { items[it].overlaps(items[i]) } })
            return "Bounding boxes overlap • check spacing"
        return null
    }
    fun reset() {
        (objects + listOfNotNull(tower)).forEach { it.dx = 0f; it.dy = 0f }
        showTower = tower != null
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
    external fun expand(xyz: ByteBuffer, faces: ByteBuffer, paint: ByteBuffer, base: Int,
                        usage: IntArray, limit: Int, destination: ByteBuffer?): Int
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
    fun face(a: Int, b: Int, c: Int, code: String) {
        if (faces.remaining() < 16) faces = grow(faces,16)
        if (paint.remaining() < code.length) paint = grow(paint,code.length)
        for (digit in code) paint.put(digit.digitToInt(16).toByte())
        faces.putInt(a).putInt(b).putInt(c).putInt(paint.position())
    }
    private fun written(buf: ByteBuffer): ByteBuffer {
        val view = buf.duplicate()
        view.flip()
        return view.slice().order(ByteOrder.nativeOrder())
    }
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
        if (ids.capacity()/16 > budget) throw PreviewLimit("This plate exceeds the available preview memory.")
        val n = Geometry.expand(xyz,ids,codes,base,used,budget,null)
        if (n == -2) throw PreviewLimit("Detailed paint exceeds the available preview memory.")
        require(n in 1..budget)
        val data = storage.allocate(n*24)
        require(Geometry.expand(xyz,ids,codes,base,used,n,data) == n)
        return Mesh(data, Bounds(l,b,r,t,h), used.indices.filter { used[it]!=0 }.toSet(), ids.capacity()/16,floor,
            if (keepTopology) Topology(xyz,ids) else null)
    }
}
