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
    private var leaves = 10_000_000
    private var topologyBudget = 32 * 1024 * 1024
    private var references = 0
    private var transformedVertices = 0
    private var traversals = 0

    fun load(): List<Plate> {
        for (e in zip.entries()) {
            require(!e.name.startsWith('/') && '\\' !in e.name && ".." !in e.name.split('/'))
            require(paths.add(e.name.lowercase()))
        }
        if (zip.getEntry(META) != null) xml(META)
        xml(ROOT)
        require(items.isNotEmpty() && items.size <= 128)
        val groups = sortedMapOf<Int,MutableList<Placement>>()
        val perPlate = mutableMapOf<Int,Int>()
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
            val parts = mutableListOf<Mesh>()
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
                    if (transformedVertices > 6_000_000) throw PreviewLimit("Too many repeated vertices in this project.")
                    val base = bases[id to k.id] ?: bases[id to 0] ?: 1
                    val keep = mesh.topologyBytes <= topologyBudget && mesh.canSection
                    if (keep) topologyBudget -= mesh.topologyBytes
                    val available = min(leaves,perPlate[plate] ?: storage.plateLimit)
                    val part = mesh.build(chain,x,y,base,colors,available,keep)
                    perPlate[plate] = available - part.data.capacity()/24
                    leaves -= part.data.capacity()/24
                    parts.add(part)
                } else {
                    require(resource.links.isNotEmpty())
                    resource.links.forEach { follow(it, chain) }
                }
            }
            follow(item,emptyList())
            require(parts.isNotEmpty())
            val bounds = Bounds(parts.minOf { it.bounds.l },parts.minOf { it.bounds.b },
                parts.maxOf { it.bounds.r },parts.maxOf { it.bounds.t },parts.maxOf { it.bounds.height })
            groups.getOrPut(plate) { mutableListOf() }.add(Placement(parts,bounds,false,Source(id,instance,needed),on))
        }
        require(groups.isNotEmpty())
        return groups.map { (number,objects) ->
            Plate(number,objects,estimateTower(layout,number,objects.filter { it.on }.ifEmpty { objects }))
                .also { it.towered = layout.tower }
        }
    }

    private fun xml(file: String) {
        require(read.add(file) && read.size <= 130)
        val entry = requireNotNull(zip.getEntry(file))
        if (entry.size > bytesLeft) throw PreviewLimit("Uncompressed model data exceeds 512 MiB.")
        require(entry.size > 0 && (file != META || entry.size <= 4_194_304))
        bytesLeft -= entry.size
        parseCheckedXml(zip, entry, Handler(file))
    }

    companion object {
        const val MAX_XML = 512L shl 20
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
                    if (++vertices > 3_500_000) throw PreviewLimit("Project exceeds 3.5 million vertices.")
                    requireNotNull(mesh).vertex(a.getValue("x").toFloat(), a.getValue("y").toFloat(),
                        a.getValue("z").toFloat())
                }
                "triangle" -> {
                    if (++faces > 6_000_000) throw PreviewLimit("Project exceeds 6 million source triangles.")
                    val code = a.getValue("paint_color") ?: a.getValue("slic3rpe:mmu_segmentation") ?: ""
                    nibbles += code.length
                    require(code.length <= 65536 && nibbles <= 16_000_000)
                    requireNotNull(mesh).face(a.getValue("v1").toInt(),a.getValue("v2").toInt(),
                        a.getValue("v3").toInt(),code)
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
