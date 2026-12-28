package org.footsy.app

import java.io.FilterInputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import kotlin.math.*

private const val ROOT = "3D/3dmodel.model"
private const val META = "Metadata/model_settings.config"
private data class Key(val file: String, val id: Int)
private data class Link(val key: Key, val transform: Transform)
private class Resource {
    val links = mutableListOf<Link>()
    var mesh: RawMesh? = null
}

/** Read selected XML members in place. Never extract files or resolve external URLs. */
internal class ModelArchive(private val zip: ZipFile, private val layout: Layout, private val colors: Int,
                            private val storage: MeshStorage) {
    private val resources = mutableMapOf<Key,Resource>()
    private data class Item(val link: Link, val instance: Int, val on: Boolean)
    private val items = mutableListOf<Item>()
    private val plateFor = mutableMapOf<Pair<Int,Int>,Int>()
    private val bases = mutableMapOf<Pair<Int,Int>,Int>()
    private val skip = mutableSetOf<Pair<Int,Int>>()
    private val paths = mutableSetOf<String>()
    private val read = mutableSetOf<String>()
    private var plates = 0
    private var bytesLeft = MAX_XML
    private var vertices = 0
    private var faces = 0
    private var nibbles = 0
    private var topologyBudget = 32 * 1024 * 1024
    private var references = 0
    private var transformedVertices = 0L
    private var traversals = 0

    fun load(): List<Plate> {
        for (e in zip.entries()) {
            require(!e.name.startsWith('/') && '\\' !in e.name && ".." !in e.name.split('/'))
            require(paths.add(e.name.lowercase()))
        }
        if (zip.getEntry(META) != null) xml(META)
        xml(ROOT)
        require(items.isNotEmpty() && items.size <= 128)
        val waiting = mutableListOf<Waiting>()
        val columns = ceil(sqrt(max(1,plates).toDouble())).toInt()
        for ((item, instance, on) in items) {
            val id = item.key.id
            val plate = plateFor[id to instance] ?: when {
                // A model that is off can sit beside every plate. It never prints, so leave it out.
                !on && plates > 0 -> continue
                plates <= 1 -> 1
                else -> error("Unknown plate")
            }
            val needed = mutableMapOf<String,MutableSet<Int>>()
            val x = PlateSelection.originX(plate,columns,layout).toFloat()
            val y = PlateSelection.originY(plate,columns,layout).toFloat()
            val parts = mutableListOf<Shape>()
            fun follow(link: Link, parents: List<Transform>) {
                require(++traversals <= 1024 && parents.size < 16)
                val k = link.key
                needed.getOrPut(k.file) { mutableSetOf() }.add(k.id)
                if (k.file !in read) xml(k.file)
                val resource = resources.getValue(k)
                val chain = parents + link.transform
                val mesh = resource.mesh
                if (mesh != null) {
                    if ((id to k.id) in skip) return
                    require(resource.links.isEmpty())
                    transformedVertices += mesh.vertexCount
                    if (transformedVertices > 24_000_000) throw PreviewLimit("This project repeats detailed models too often for Footsy to show.")
                    val base = bases[id to k.id] ?: bases[id to 0] ?: 1
                    parts.add(Shape(mesh,chain,base))
                } else {
                    require(resource.links.isNotEmpty())
                    resource.links.forEach { follow(it, chain) }
                }
            }
            follow(item,emptyList())
            require(parts.isNotEmpty())
            waiting.add(Waiting(plate,parts,Source(id,instance,needed),on,x,y))
        }
        val groups = sortedMapOf<Int,MutableList<Placement>>()
        val room = room(waiting)
        for (item in waiting) {
            val parts = item.shapes.map { shape ->
                val mesh = shape.mesh
                val keep = mesh.topologyBytes <= topologyBudget && mesh.canSection
                if (keep) topologyBudget -= mesh.topologyBytes
                mesh.build(shape.chain,item.x,item.y,shape.base,colors,room.getValue(shape),keep)
            }
            val bounds = Bounds(parts.minOf { it.bounds.l },parts.minOf { it.bounds.b },
                parts.maxOf { it.bounds.r },parts.maxOf { it.bounds.t },parts.maxOf { it.bounds.height })
            groups.getOrPut(item.plate) { mutableListOf() }.add(Placement(parts,bounds,false,item.source,item.on))
        }
        require(groups.isNotEmpty())
        return groups.map { (number,objects) ->
            Plate(number,objects,estimateTower(layout,number,objects.filter { it.on }.ifEmpty { objects }))
                .also { it.towered = layout.tower }
        }
    }

    private class Shape(val mesh: RawMesh, val chain: List<Transform>, val base: Int)
    private class Waiting(val plate: Int, val shapes: List<Shape>, val source: Source, val on: Boolean, val x: Float, val y: Float)

    /**
     * How many triangles every shape may use on screen. Usually all it has. When a plate has more than the phone can
     * show, its most detailed shapes are drawn a little simpler. Orca always gets every triangle of the file.
     */
    private fun room(waiting: List<Waiting>): Map<Shape,Int> {
        val out = java.util.IdentityHashMap<Shape,Int>()
        val plates = waiting.groupBy { it.plate }.values.map { list -> list.flatMap { it.shapes } }
        val most = plates.map { shapes -> min(shapes.sumOf { it.mesh.triangles.toLong() },storage.plateLimit.toLong()) }
        val share = min(1.0,ALL/most.sum().toDouble())
        plates.forEachIndexed { i,shapes ->
            var left = (most[i]*share).toLong()
            // Simple shapes first. They keep every triangle, and the rest is for the detailed ones.
            shapes.sortedBy { it.mesh.triangles }.forEachIndexed { n,shape ->
                val part = left/(shapes.size-n)
                val need = shape.mesh.triangles
                out[shape] = if (need <= part) need else min(part,SIMPLE.toLong()).toInt().coerceAtLeast(LEAST)
                left -= out.getValue(shape)
            }
        }
        return out
    }

    private fun xml(file: String) {
        require(read.add(file) && read.size <= 130)
        val entry = requireNotNull(zip.getEntry(file))
        if (entry.size > bytesLeft) throw PreviewLimit("This project is too large for Footsy to open.")
        require(entry.size > 0 && (file != META || entry.size <= 4_194_304))
        bytesLeft -= entry.size
        if (file == META) parseCheckedXml(zip, entry, Handler(file)) else parseModel(zip, entry, Handler(file))
    }

    companion object {
        const val MAX_XML = 768L shl 20
        /** Triangles on screen for the whole project, for one simplified shape, and the least that still shows something. */
        private const val ALL = 10_000_000
        private const val SIMPLE = 1_500_000
        private const val LEAST = 2_000
        /** The largest numbers that fit the buffers of [MeshStorage]. */
        const val POINTS = 8_000_000
        const val FACES = 8_000_000
        const val PAINT = 32_000_000
        internal fun parseModel(zip: ZipFile, entry: java.util.zip.ZipEntry, handler: DefaultHandler) =
            zip.getInputStream(entry).use { ModelXml(it, handler, entry.size, entry.crc).read() }
        internal fun parseCheckedXml(zip: ZipFile, entry: java.util.zip.ZipEntry, handler: DefaultHandler) {
            val crc = CRC32()
            var left = entry.size
            var previous = 0
            zip.getInputStream(entry).buffered().use { source ->
                // Only UTF-8 is supported. Reject DTDs, entities and alternate byte encodings
                // before the parser sees the declaration, including across chunk boundaries.
                val checked = object : FilterInputStream(source) {
                    private fun accept(value: Int) {
                        require(--left >= 0 && value != 0 && !(previous == 60 && value == 33))
                        previous = value
                    }
                    override fun read(): Int = super.read().also { if (it >= 0) { accept(it); crc.update(it) } }
                    override fun read(buf: ByteArray, off: Int, len: Int): Int {
                        val n = super.read(buf,off,len)
                        if (n > 0) {
                            for (i in off until off+n) accept(buf[i].toInt())
                            crc.update(buf,off,n)
                        }
                        return n
                    }
                }
                val parser = SAXParserFactory.newInstance().apply { isNamespaceAware = false }.newSAXParser()
                parser.parse(InputSource(checked.reader(Charsets.UTF_8)), handler)
                require(left == 0L && crc.value == entry.crc)
            }
        }
    }

    private inner class Handler(val file: String) : DefaultHandler() {
        var depth = 0
        var obj = 0
        var part = 0
        var inPlate = false
        var inInstance = false
        var objectId = 0
        var instance = 0
        var current: Resource? = null
        var mesh: RawMesh? = null
        val instances = mutableMapOf<Int,Int>()
        override fun resolveEntity(publicId: String?, systemId: String?): InputSource =
            throw SAXException("External entity")

        override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
            require(++depth <= 64 && a.length <= 96)
            if (file == META) {
                when (q) {
                    "plate" -> { inPlate = true; require(++plates <= 64) }
                    "model_instance" -> { inInstance = true; objectId = 0; instance = 0 }
                    "object" -> obj = a.getValue("id").toInt()
                    "part" -> {
                        part = a.getValue("id").toInt()
                        if ((a.getValue("subtype") ?: "normal_part") != "normal_part") skip.add(obj to part)
                    }
                    "metadata" -> {
                        val value = a.getValue("value") ?: return
                        when (a.getValue("key")) {
                            "object_id" -> if (inInstance) objectId = value.toInt()
                            "instance_id" -> if (inInstance) instance = value.toInt()
                            "extruder" -> if (obj > 0 && value.toInt() > 0) bases[obj to part] = value.toInt()
                        }
                    }
                }
                return
            }
            when (q) {
                "model" -> require((a.getValue("unit") ?: "millimeter") == "millimeter")
                "object" -> {
                    val id = a.getValue("id").toInt()
                    val resource = Resource()
                    require(id > 0 && resources.size < 512 && resources.put(Key(file,id),resource) == null)
                    current = resource
                }
                "component", "item" -> {
                    require(++references <= 1024)
                    val path = a.getValue("p:path")?.removePrefix("/") ?: file
                    require(path.startsWith("3D/") && path.endsWith(".model") && path.length < 256)
                    val id = a.getValue("objectid").toInt()
                    val ref = Link(Key(path,id),Transform(a.getValue("transform")))
                    if (q == "component") requireNotNull(current).links.add(ref)
                    else if (file == ROOT) {
                        val index = instances[id] ?: 0
                        instances[id] = index+1
                        items.add(Item(ref,index,a.getValue("printable") !in setOf("0","false")))
                    }
                }
                "mesh" -> {
                    val resource = requireNotNull(current)
                    require(resource.mesh == null)
                    mesh = RawMesh(storage)
                    resource.mesh = mesh
                }
                "vertex" -> {
                    if (++vertices > POINTS) throw PreviewLimit("This project has more than 8 million points, too many for Footsy.")
                    a as ModelXml.Fields
                    requireNotNull(mesh).vertex(a.float("x"),a.float("y"),a.float("z"))
                }
                "triangle" -> {
                    if (++faces > FACES) throw PreviewLimit("This project has more than 8 million triangles, too many for Footsy.")
                    a as ModelXml.Fields
                    var code = a.getIndex("paint_color")
                    if (code < 0) code = a.getIndex("slic3rpe:mmu_segmentation")
                    val size = if (code < 0) 0 else a.size(code)
                    nibbles += size
                    require(size <= 65536)
                    if (nibbles > PAINT) throw PreviewLimit("The painting in this project is too detailed for Footsy.")
                    requireNotNull(mesh).face(a.int("v1"),a.int("v2"),a.int("v3"),a,code,size)
                }
            }
        }
        override fun endElement(uri: String?, local: String?, q: String) {
            depth--
            when (q) {
                "object" -> { obj = 0; current = null }
                "part" -> part = 0
                "mesh" -> mesh = null
                "plate" -> inPlate = false
                "model_instance" -> if (file == META) {
                    require(inPlate && objectId > 0 && plateFor.put(objectId to instance,plates)==null)
                    inInstance = false
                }
            }
        }
    }
}
