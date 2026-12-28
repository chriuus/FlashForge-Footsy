package org.footsy.app

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.Writer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** Rebuild an editable plate in private storage. No archive member is extracted by path. */
internal object CreatorArchive {
    private const val ROOT = "3D/3dmodel.model"
    private const val META = "Metadata/model_settings.config"
    private const val CONFIG = "Metadata/project_settings.config"
    private const val HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
    /** Orca names these files after the model, so any name can be read. The copy gets names of its own. */
    private val objectPath = Regex("3D/Objects/[^/\\\\\\p{Cntrl}]{1,240}[.]model")
    private fun MutableSet<String>.renamed(path: String): String { add(path); return "3D/Objects/object_${indexOf(path) + 1}.model" }
    private const val PLAIN = "1 0 0 0 1 0 0 0 1 0 0 0"
    private val decimal = Regex("-?([0-9]+([.][0-9]*)?|[.][0-9]+)([Ee][+-]?[0-9]+)?")
    private val spaces = Regex("\\s+")
    private val modelTags = setOf("resources","components","build","mesh","vertices","triangles")
    private val metaTags = setOf("config","model_instance","assemble")
    /** Notes for the editor, such as the typed words behind raised text. The shape itself is in the mesh. */
    private val editing = setOf("mesh_stat","text_info","slic3rpe:text","slic3rpe:shape")
    private val subtypes = setOf("normal_part","negative_part","modifier_part","support_enforcer","support_blocker")
    private val paintKeys = setOf("paint_supports","paint_seam","paint_fuzzy_skin")
    private val axes = arrayOf("x","y","z")
    private val corners = arrayOf("v1","v2","v3")
    private val identifiers = setOf("object_id","instance_id","identify_id","plater_id")
    data class Result(val file: File, val physical: Int, val mixes: Int, val notes: Set<String>,
                      val rows: Int)

    fun convert(input: File, target: JsonObject, job: File, choice: ToolChoice? = null,
                plate: Int? = null): Result {
        val project = input.inputStream().use { ProjectReader.inspect(it, job) }
        require(!project.previewError && project.plates.isNotEmpty())
        return rebuild(input, project, target, job, choice, plate)
    }

    internal class Index(val project: Project, val source: JsonObject,
                         val global: MutableSet<Int> = mutableSetOf(),
                         val byObject: MutableMap<Int,MutableSet<Int>> = mutableMapOf(),
                         val byPlate: MutableMap<Int,MutableSet<Int>> = mutableMapOf(), var plateCount: Int = 0,
                         /** Strength settings that some models have for themselves. */
                         val own: MutableSet<String> = mutableSetOf(),
                         /** The highest number that the file gives to a model on a plate. */
                         var numbers: Int = 0) {
        /** The same file with an edited layout. */
        fun on(edited: Project) = Index(edited,source,global,byObject,byPlate,plateCount,own,numbers)

        fun plan(number: Int?, choice: ToolChoice? = null, filaments: Map<Int, Filaments.Profile> = emptyMap(),
                 extras: Extras = Extras()): CreatorPlan {
            val scoped = if (number == null) project else
                project.copy(plates = listOf(project.plates.single { it.number == number }))
            require(scoped.plates.isNotEmpty())
            val outside = scoped.plates.flatMap { it.printing }.filter { !it.bounds.onBed() }
            if (outside.isNotEmpty()) throw OffBed(outside.firstOrNull(BedFit::tooLarge))
            scoped.plates.firstOrNull { it.printing.isEmpty() }?.let { throw NothingToPrint(it.number) }
            // The file only has the plates it came with, so additional ones can only be written one by one.
            if (scoped.plates.size > 1) require(project.layout.width == 256f && project.layout.depth == 256f &&
                scoped.plates.all { it.number == it.from })
            val columns = kotlin.math.ceil(kotlin.math.sqrt(maxOf(1,plateCount).toDouble())).toInt()
            val selection = PlateSelection(number,scoped.plates,project.layout,columns)
            val used = scoped.plates.flatMap { it.colors }.toMutableSet()
            used.addAll(global)
            for ((id, refs) in byObject) if (id in selection.instances) used.addAll(refs)
            for ((id, refs) in byPlate) if (number == null || id == scoped.plates.single().from) used.addAll(refs)
            return CreatorPlan(scoped, used, choice, selection, filaments, extras)
        }
    }

    internal fun index(zip: ZipFile, project: Project): Index {
        val settings = requireNotNull(zip.getEntry(CONFIG))
        require(settings.size in 1..2097152)
        val source = zip.getInputStream(settings).use { stream ->
            val bytes = ByteArray(settings.size.toInt())
            java.io.DataInputStream(stream).readFully(bytes)
            require(stream.read() == -1)
            require(java.util.zip.CRC32().apply { update(bytes) }.value == settings.crc)
            JsonParser.parseString(bytes.decodeToString(throwOnInvalidSequence = true)).asJsonObject
        }
        val index = Index(project, source)
        fun use(value: String, used: MutableSet<Int> = index.global) {
            val id = value.toInt()
            require(id in 0..project.rows.size)
            if (id != 0) used.add(id)
        }
        for (key in ProcessRules.references) source[key]?.let { use(it.asString) }
        val meta = requireNotNull(zip.getEntry(META))
        require(meta.size in 1..4194304)
        ModelArchive.parseCheckedXml(zip, meta, object : DefaultHandler() {
            var refs = index.global
            var modifier = false
            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                if (q == "plate") refs = index.byPlate.getOrPut(++index.plateCount) { mutableSetOf() }
                if (q == "object") refs = index.byObject.getOrPut(a.getValue("id").toInt()) { mutableSetOf() }
                if (q == "part") modifier = a.getValue("subtype").let { it != null && it != "normal_part" }
                if (q == "metadata" && !modifier && a.getValue("key") in setOf(Extras.WALL, Extras.INFILL)) index.own.add(a.getValue("key"))
                if (q == "metadata" && a.getValue("key") == "identify_id") index.numbers = maxOf(index.numbers,a.getValue("value").toInt())
                if (q == "metadata" && (a.getValue("key") == "extruder" ||
                        a.getValue("key") in ProcessRules.references)) use(a.getValue("value"), refs)
            }
            override fun endElement(uri: String?, local: String?, q: String) {
                if (q == "plate" || q == "object") refs = index.global
                if (q == "part") modifier = false
            }
        })
        require(project.plates.map { it.from }.distinct() == (1..index.plateCount).toList()) { "Missing plate membership" }
        return index
    }

    internal fun rebuild(input: File, project: Project, target: JsonObject, job: File,
                         choice: ToolChoice? = null, plate: Int? = null, filaments: Map<Int, Filaments.Profile> = emptyMap(),
                         extras: Extras = Extras()): Result = ZipFile(input).use { zip ->
        val index = index(zip, project)
        val source = index.source
        val plan = index.plan(plate, choice, filaments, extras)
        val notes = sortedSetOf<String>()
        if (project.physical.size > plan.colors.size)
            notes.add("Removed ${project.physical.size-plan.colors.size} unused filament definition(s).")
        if (plan.colors.size > plan.physical.size)
            notes.add("Printed ${plan.colors.size} source colors with ${plan.physical.size} spools.")
        if (plan.choice.mixed.isNotEmpty()) notes.add("${plan.choice.mixed.size} colors are mixed by alternating layers.")
        if (source.get("wipe_tower_rotation_angle")?.asDouble?.let { it != 0.0 } == true)
            notes.add("Tower rotation reset. Check clearance in Orca.")
        val models = plan.project.plates.flatMap { it.objects }
        models.count { !it.on }.let { if (it > 0) notes.add("Left out $it ${if (it == 1) "model" else "models"} turned off on the plate.") }
        models.count { it.on && it.original == null && (it.dx != 0f || it.dy != 0f) }.let { if (it > 0) notes.add("Moved $it ${if (it == 1) "model" else "models"} as arranged.") }
        fun note(what: String, test: (Placement) -> Boolean) = models.count { it.on && test(it) }.let { if (it > 0) notes.add("$what $it ${if (it == 1) "model" else "models"}.") }
        note("Turned") { it.turn != 0f }
        note("Resized") { it.size != 1f }
        note("Copied") { it.original != null }
        val config = plan.configure(target, source, notes)
        val output = File.createTempFile("converted-", ".3mf", job)
        try {
            ZipOutputStream(output.outputStream().buffered()).use { dest ->
                // A detailed model is hundreds of megabytes of text. The copy is private, so speed counts more than size.
                if (zip.entries().asSequence().sumOf { it.size } > 64L shl 20) dest.setLevel(java.util.zip.Deflater.BEST_SPEED)
                val writer = Plain(dest)
                fun entry(name: String, write: () -> Unit) {
                    dest.putNextEntry(ZipEntry(name))
                    write()
                    writer.flush()
                    dest.closeEntry()
                }
                val paths = linkedSetOf<String>()
                var budget = ModelArchive.MAX_XML
                fun xml(name: String, copy: String = name) = entry(copy) {
                    val part = requireNotNull(zip.getEntry(name))
                    require(part.size in 1..budget)
                    budget -= part.size
                    writer.write(HEADER)
                    val clean = CleanXml(writer, name == META, name == ROOT, plan, paths, notes, name, index.numbers)
                    if (name == META) ModelArchive.parseCheckedXml(zip, part, clean) else ModelArchive.parseModel(zip, part, clean)
                }
                xml(ROOT)
                val done = mutableSetOf<String>()
                while (true) {
                    val next = paths.firstOrNull { it !in done } ?: break
                    require(done.size < 128)
                    done.add(next)
                    xml(next, paths.renamed(next))
                }
                xml(META)
                entry(CONFIG) { writer.write(config.toString()) }
                entry("[Content_Types].xml") {
                    writer.write(HEADER + """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="model" ContentType="application/vnd.ms-package.3dmanufacturing-3dmodel+xml"/><Default Extension="config" ContentType="application/octet-stream"/></Types>""")
                }
                fun links(file: String, list: Collection<String>) = entry(file) {
                    writer.write(HEADER + """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                    list.forEachIndexed { i, path ->
                        writer.write("""<Relationship Target="/$path" Id="rel-${i+1}" Type="http://schemas.microsoft.com/3dmanufacturing/2013/01/3dmodel"/>""")
                    }
                    writer.write("</Relationships>")
                }
                links("_rels/.rels", listOf(ROOT))
                links("3D/_rels/3dmodel.model.rels", paths.map { paths.renamed(it) })
            }
            Result(output, plan.physical.size, plan.mixes.size, notes, plan.rows.size)
        } catch (failure: Throwable) {
            output.delete()
            throw failure
        }
    }

    private fun number(s: String): String {
        require(s.length in 1..32 && decimal.matches(s) && s.toDouble() in -1e6..1e6)
        return s
    }
    private fun vector(s: String, count: Int) = s.trim().split(spaces).also {
        require(it.size == count)
        it.forEach(::number)
    }.joinToString(" ")

    private class CleanXml(private val sink: Plain, val meta: Boolean, val root: Boolean,
                           val plan: CreatorPlan, val paths: MutableSet<String>,
                           val notes: MutableSet<String>, val file: String, private var numbers: Int) : DefaultHandler() {
        private val selection = requireNotNull(plan.selection)
        /** A plate member is held back until its object is known, because models that are off are left out. */
        private var held: java.io.StringWriter? = null
        private val w: Writer get() = held ?: sink
        private var skipping = 0
        private val occurrences = mutableMapOf<Int,Int>()
        private var objectId: Int? = null
        private var instanceId: Int? = null
        private var identifyId: Int? = null
        private var placing: String? = null

        private fun selected(s: PlateSelection, q: String, a: Attributes): Boolean = when {
            meta && q == "plate" -> s.from == null || plate == s.from
            meta && q == "object" -> a.getValue("id").toInt() in s.instances
            meta && q == "assemble_item" -> {
                val obj = a.getValue("object_id").toInt()
                val instance = a.getValue("instance_id")?.toInt()
                obj in s.instances && (instance == null || instance in s.instances.getValue(obj))
            }
            !meta && q == "object" -> a.getValue("id").toInt() in s.resources.getValue(file)
            !meta && q == "item" -> {
                require(root)
                val obj = a.getValue("objectid").toInt()
                val instance = occurrences[obj] ?: 0
                occurrences[obj] = instance + 1
                item = instance
                instance in s.instances[obj].orEmpty()
            }
            else -> true
        }

        private var item = 0
        private fun transform(a: Attributes, obj: Int?, instance: Int = 0) {
            val raw = a.getValue("transform")
            if (obj != null) attr("transform",vector(selection.local(vector(raw ?: PLAIN,12),obj,instance),12))
            else if (raw != null) attr("transform",vector(raw,12))
        }
        private var depth = 0
        private var plate = 0
        private var modifier = false
        private fun attr(key: String, value: String) {
            // Only validated numbers, enum literals and generated values enter the writer.
            require(value.none { it == '"' || it == '<' || it == '&' || it.code < 32 })
            w.write(" $key=\"$value\"")
        }
        private fun id(a: Attributes, key: String) = attr(key,
            a.getValue(key).toInt().also { require(it >= 0) }.toString())

        override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
            require(++depth <= 64 && a.length <= 96)
            if (skipping > 0) return
            if (!meta && (q == "vertex" || q == "triangle")) return point(q,a as ModelXml.Fields)
            if (meta && q == "plate") plate++
            if (!selected(selection,q,a)) {
                skipping = depth
                return
            }
            if (depth == 1) require(q == if (meta) "config" else "model")
            if (q == "metadata") {
                if (meta) metadata(a)
                return
            }
            if (meta && q in editing) { skipping = depth; return }
            if (meta && q == "model_instance") { require(held == null); held = java.io.StringWriter() }
            w.write("<")
            w.write(q)
            if (meta) when (q) {
                in metaTags -> Unit
                "plate" -> Unit
                "object" -> id(a, "id")
                "part" -> {
                    id(a, "id")
                    val type = a.getValue("subtype") ?: "normal_part"
                    require(type in subtypes)
                    attr("subtype", type)
                    modifier = type != "normal_part"
                }
                "assemble_item" -> {
                    for (k in listOf("object_id","volume_id")) if (a.getValue(k) != null) id(a,k)
                    val instance = a.getValue("instance_id")?.toInt()
                    if (instance != null) {
                        require(instance >= 0)
                        val mapped = selection.index(a.getValue("object_id").toInt(),instance)
                        attr("instance_id",mapped.toString())
                    }
                    transform(a,if (instance != null && a.getValue("volume_id") == null) a.getValue("object_id").toInt() else null,instance ?: 0)
                    a.getValue("offset")?.let { attr("offset", vector(it,3)) }
                }
                else -> error("Unsupported model setting element")
            } else when (q) {
                "model" -> {
                    require(depth == 1 && (a.getValue("unit") ?: "millimeter") == "millimeter")
                    w.write(""" unit="millimeter" xml:lang="en-US" xmlns="http://schemas.microsoft.com/3dmanufacturing/core/2015/02" xmlns:p="http://schemas.microsoft.com/3dmanufacturing/production/2015/06" xmlns:BambuStudio="http://schemas.bambulab.com/package/2021" requiredextensions="p"""")
                }
                in modelTags -> Unit
                "object" -> { id(a,"id"); attr("type","model") }
                "component","item" -> {
                    id(a,"objectid")
                    a.getValue("p:path")?.let {
                        val path = it.removePrefix("/")
                        require(q == "component" && objectPath.matches(path))
                        attr("p:path","/" + paths.renamed(path))
                    }
                    transform(a,if (q == "item") a.getValue("objectid").toInt() else null,item)
                    if (q == "item") {
                        attr("printable","1")
                        objectId = a.getValue("objectid").toInt()
                        placing = vector(a.getValue("transform") ?: PLAIN,12)
                    }
                }
                else -> error("Unsupported geometry element")
            }
            w.write(">")
            if (q == "model") {
                if (root) w.write("""<metadata name="Application">OrcaSlicer-2.5.4</metadata>""")
                w.write("""<metadata name="BambuStudio:3mfVersion">1</metadata><metadata name="BambuStudio:MmPaintingVersion">1</metadata>""")
            }
            if (q == "plate") {
                field("filament_map_mode","Manual")
                field("filament_maps",plan.tools.joinToString(" "))
            }
        }
        /** Short paint repeats a lot. */
        private val painted = HashMap<String,String>()
        /** Points and triangles are nearly the whole file, so their checked digits are copied as they are. */
        private fun point(q: String, a: ModelXml.Fields) {
            if (q == "vertex") {
                sink.write("<vertex")
                for (key in axes) {
                    val i = a.required(key)
                    require(a.size(i) in 1..32 && a.decimal(i) && a.double(i) in -1e6..1e6)
                    sink.write(if (key === axes[0]) " x=\"" else if (key === axes[1]) " y=\"" else " z=\"")
                    a.copy(i,sink)
                    sink.write("\"")
                }
            } else {
                sink.write("<triangle")
                for (key in corners) {
                    val i = a.required(key)
                    require(a.size(i) in 1..9 && a.digits(i))
                    sink.write(if (key === corners[0]) " v1=\"" else if (key === corners[1]) " v2=\"" else " v3=\"")
                    a.copy(i,sink)
                    sink.write("\"")
                }
                for (i in 0 until a.length) when (val key = a.getQName(i)) {
                    // Only the auto-orient button of the desktop slicers reads face_property.
                    "v1","v2","v3","face_property" -> Unit
                    "paint_color","slic3rpe:mmu_segmentation" -> {
                        val v = a.getValue(i)
                        attr("paint_color",if (v.length <= 4) painted.getOrPut(v) { plan.paint(v) } else plan.paint(v))
                    }
                    in paintKeys -> {
                        val v = a.getValue(i)
                        require(v.length <= 65536 && v.all { it.digitToIntOrNull(16) != null })
                        attr(key,v)
                    }
                    else -> error("Unsupported triangle attribute")
                }
            }
            sink.write("/>")
        }
        private fun field(key: String, value: String) {
            w.write("<metadata")
            attr("key",key); attr("value",value)
            w.write("/>")
        }
        private fun metadata(a: Attributes) {
            val key = a.getValue("key") ?: return
            val value = a.getValue("value") ?: return
            when (key) {
                "plater_id" -> if (selection.number != null) return field(key,"1")
                "object_id" -> objectId = value.toInt()
                "instance_id" -> { instanceId = value.toInt(); return }
                "identify_id" -> { identifyId = value.toInt().also { require(it >= 0) }; return }
            }
            when (key) {
                "extruder" -> field(key,plan.id(value.toInt()).toString())
                "matrix" -> field(key,vector(value,16))
                in identifiers -> field(key,value.toInt().also { require(it >= 0) }.toString())
                "name" -> field(key,"Model")
                "plater_name" -> field(key,"Plate $plate")
                "locked" -> field(key,if (value == "true") "true" else "false")
                in ProcessRules.keys -> if (!plan.extras.replaces(key, modifier)) {
                    val safe = ProcessRules.value(key,value,plan)
                    if (safe != null) field(key,safe) else notes.add("Target default for $key")
                }
                else -> Unit
            }
        }
        override fun endElement(uri: String?, local: String?, q: String) {
            if (skipping > 0) {
                if (depth == skipping) skipping = 0
                depth--
                return
            }
            depth--
            if (meta && q == "model_instance") {
                val obj = requireNotNull(objectId)
                val instance = instanceId ?: 0
                objectId = null
                instanceId = null
                val number = identifyId
                identifyId = null
                val text = requireNotNull(held).toString()
                held = null
                val count = selection.count(obj,instance)
                if (count == 0) return
                repeat(count) { nth ->
                    if (nth > 0) sink.write("</$q>")
                    sink.write(text)
                    field("instance_id",selection.index(obj,instance,nth).toString())
                    // Orca tells the models on a plate apart by this number.
                    if (number != null) field("identify_id",(if (nth == 0 || number == 0) number else ++numbers).toString())
                }
            }
            if (meta && q == "part") modifier = false
            if (q != "metadata" && (meta || q != "vertex" && q != "triangle")) w.write("</$q>")
            placing?.let { from ->
                // Copies are more build items of the same object, right after the first one.
                val obj = requireNotNull(objectId)
                placing = null
                objectId = null
                for (nth in 1 until selection.count(obj,item)) {
                    w.write("<item")
                    attr("objectid",obj.toString())
                    attr("transform",vector(selection.local(from,obj,item,nth),12))
                    attr("printable","1")
                    w.write("></item>")
                }
            }
        }
    }
}
