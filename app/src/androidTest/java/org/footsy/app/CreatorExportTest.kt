@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.ContentValues
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class CreatorExportTest : InstrumentationTestCase() {
    private fun routes(project: Project, vararg pairs: Pair<Int,Int>) = ToolChoice(
        pairs.associate { it.second to project.rows[it.first-1].hex },pairs.associate { it.first to Blend.of(it.second) })
    private fun fixture(): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun entry(path: String, value: String) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(value.toByteArray())
                zip.closeEntry()
            }
            entry("Metadata/project_settings.config", """{
                "filament_type":["PLA","PLA","PLA","PLA"],
                "filament_colour":["#FFFFFF","#FF0000","#0000FF","#8844AA"],
                "filament_is_mixed":["0","0","0","1"],
                "filament_mixed_components":["","","","2,3"],
                "filament_mixed_sublayer_ratios":["","","","0.4,0.6"],
                "enable_mixed_color_sublayer":"1",
                "support_filament":"3","wall_loops":"3","layer_height":"0.16",
                "machine_start_gcode":"UNTRUSTED","machine_end_gcode":"UNTRUSTED",
                "post_process":["UNTRUSTED"],"nozzle_temperature":["999"],
                "print_host":"UNTRUSTED","change_filament_gcode":"UNTRUSTED"
            }""")
            entry("3D/3dmodel.model", """<model><metadata name="Designer">UNTRUSTED</metadata>
              <resources><object id="1"><mesh><vertices>
              <vertex x="100" y="100" z="0"/><vertex x="120" y="100" z="0"/>
              <vertex x="105" y="110" z="5"/></vertices>
              <triangles><triangle v1="0" v2="1" v3="2" paint_color="1C"/></triangles>
              </mesh></object></resources><build><item objectid="1"/></build></model>""")
            entry("Metadata/model_settings.config", """<config>
              <object id="1"><metadata key="extruder" value="4"/>
              <metadata key="brim_type" value="no_brim"/><metadata key="enable_support" value="0"/>
              <metadata key="wall_loops" value="4"/>
              <metadata key="post_process" value="UNTRUSTED"/></object>
              <plate><metadata key="plater_id" value="1"/><model_instance>
              <metadata key="object_id" value="1"/><metadata key="instance_id" value="0"/>
              <metadata key="identify_id" value="2"/></model_instance></plate></config>""")
            entry("Metadata/plate_1.gcode", "UNTRUSTED")
        }
        return output.toByteArray()
    }

    /** Optional: opens and prepares every model staged in cache/convert-fixtures and reports what is refused. */
    fun testStagedModelsCanBePrepared() {
        val context = instrumentation.targetContext
        val files = java.io.File(context.cacheDir,"convert-fixtures").listFiles().orEmpty().sortedBy { it.length() }
        if (!CreatorExport.available(context) || files.isEmpty()) return
        fun why(e: Throwable) = "$e at " + e.stackTrace.first { "footsy" in it.className }.let { "${it.fileName}:${it.lineNumber}" }
        for (file in files) {
            val began = android.os.SystemClock.uptimeMillis()
            val said = runCatching {
                val (project, export) = CreatorExport.inspect(context,android.net.Uri.fromFile(file))
                val opened = android.os.SystemClock.uptimeMillis() - began
                val drawn = project.plates.flatMap { it.objects }.flatMap { it.parts }
                instrumentation.sendStatus(2,android.os.Bundle().apply { putString("stream",
                    "\n${file.name} opened in $opened ms, shows ${drawn.sumOf { it.data.capacity()/24 }} of ${drawn.sumOf { it.sourceFaces }} triangles") })
                // Without plates there is nothing to prepare. Read them again to see why.
                if (export == null) ZipFile(file).use { zip ->
                    val text = zip.getInputStream(zip.getEntry("Metadata/project_settings.config")).reader().readText()
                    ModelArchive(zip,Layout.read(text),project.rows.size,MeshStorage(context.cacheDir)).load()
                }
                export!!.options.map { option ->
                    val name = option.plate?.toString() ?: "all"
                    val choice = option.choice ?: return@map "$name: ${option.message}"
                    runCatching {
                        val made = export.convert(context,project,choice,option.plate,context.cacheDir).file
                        try { sameModels(project.plates.filter { option.plate == null || it.number == option.plate },ProjectReader.inspectFile(made)) }
                        finally { made.delete() }
                    }
                        .fold({ "$name: ok" },{ "$name: REFUSED ${why(it)}" })
                }.groupBy { it.substringAfter(": ") }.map { (k, v) -> v.joinToString(",") { it.substringBefore(": ") } + " " + k }.joinToString(" | ")
            }.getOrElse { "NOT OPENED ${why(it)}" }
            instrumentation.sendStatus(2,android.os.Bundle().apply {
                putString("stream","\n${file.name} ${android.os.SystemClock.uptimeMillis() - began} ms: $said") })
        }
    }

    /** Every model that prints is in the copy, where the plate view shows it. */
    private fun sameModels(shown: List<Plate>, copy: Project) {
        fun corners(plates: List<Plate>) = plates.map { p -> p.printing.map { it.bounds.run { listOf(l,b,r,t,height) } }.sortedWith(compareBy({ it[0] },{ it[1] },{ it[4] })) }
        val a = corners(shown); val b = corners(copy.plates)
        check(copy.plates.all { it.note == null } && a.map { it.size } == b.map { it.size }) { "other models" }
        a.flatten().flatten().zip(b.flatten().flatten()).forEach { (x,y) -> check(kotlin.math.abs(x-y) < .05f) { "moved $x $y" } }
    }

    /** Six large parts from a 350 mm bed need two plates here, and the second plate of the file keeps its number. */
    fun testPlatesOfALargerPrinter() {
        val context = instrumentation.targetContext
        if (!CreatorExport.available(context)) return
        val job = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(),"large-").toFile()
        try {
            val input = java.io.File(job,"source.3mf")
            ZipOutputStream(input.outputStream()).use { zip ->
                fun entry(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
                entry("Metadata/project_settings.config","""{"filament_type":["PLA","PLA"],"filament_colour":["#FFFFFF","#FF0000"],
                    "printable_area":["0x0","350x0","350x320","0x320"]}""")
                fun obj(id: Int, w: Int) = """<object id="$id"><mesh><vertices><vertex x="0" y="0" z="0"/><vertex x="$w" y="0" z="0"/>
                    <vertex x="$w" y="110" z="0"/><vertex x="0" y="110" z="5"/></vertices><triangles><triangle v1="0" v2="1" v3="2"/>
                    <triangle v1="0" v2="2" v3="3"/></triangles></mesh></object>"""
                fun item(id: Int, x: Int, y: Int) = "<item objectid=\"$id\" transform=\"1 0 0 0 1 0 0 0 1 $x $y 0\"/>"
                entry("3D/3dmodel.model","<model><resources>" + obj(1,110) + obj(2,300) + "</resources><build>" +
                    (0..5).joinToString("") { item(1,5+it%3*115,5+it/3*150) } + item(1,420+230,200) + item(2,420+10,10) + "</build></model>")
                fun instance(id: Int, n: Int) = """<model_instance><metadata key="object_id" value="$id"/><metadata key="instance_id" value="$n"/></model_instance>"""
                entry("Metadata/model_settings.config","""<config><object id="1"><metadata key="extruder" value="1"/></object>
                    <object id="2"><metadata key="extruder" value="2"/></object>
                    <plate><metadata key="plater_id" value="1"/>${(0..5).joinToString("") { instance(1,it) }}</plate>
                    <plate><metadata key="plater_id" value="2"/>${instance(1,6)}${instance(2,0)}</plate></config>""")
            }
            val (project, export) = CreatorExport.inspect(context,android.net.Uri.fromFile(input))
            assertEquals(listOf(1,2,3,4),project.plates.map { it.number })
            assertEquals(listOf(1,2,1,2),project.plates.map { it.from })
            assertEquals(6,project.plates[0].objects.size + project.plates[2].objects.size)
            assertEquals(listOf(1,2,3,4),export!!.options.map { it.plate })
            for (option in export.options.take(3)) {
                val made = export.convert(context,project,option.choice!!,option.plate,context.cacheDir).file
                try { sameModels(listOf(project.plates[option.plate!!-1]),ProjectReader.inspectFile(made)) } finally { made.delete() }
            }
            assertNull(export.options[3].choice)
            assertTrue(export.options[3].message,export.options[3].message.startsWith("Too large for your printer. A part here is 300 × 110 mm"))
        } finally { check(job.deleteRecursively()) }
    }

    /** Orca puts the name of the model in the file name. The copy must not depend on it or carry it along. */
    fun testModelFilesNamedByOrca() {
        val context = instrumentation.targetContext
        if (!CreatorExport.available(context)) return
        val job = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(),"names-").toFile()
        try {
            val input = java.io.File(job,"source.3mf")
            val names = listOf("My frog - smooth (v2)_1","K\u00f6nig & co_2","object_1")
            ZipOutputStream(input.outputStream()).use { zip ->
                fun entry(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
                entry("Metadata/project_settings.config","""{"filament_type":["PLA"],"filament_colour":["#FFFFFF"]}""")
                names.forEachIndexed { i, name -> entry("3D/Objects/$name.model", """<model><resources><object id="1"><mesh><vertices>
                    <vertex x="${20 * i}" y="10" z="0"/><vertex x="${20 * i + 5}" y="10" z="0"/><vertex x="${20 * i}" y="15" z="5"/></vertices>
                    <triangles><triangle v1="0" v2="1" v3="2"/></triangles></mesh></object></resources></model>""") }
                entry("3D/3dmodel.model","<model><resources>" + names.withIndex().joinToString("") { (i, name) ->
                    """<object id="${i + 2}"><components><component objectid="1" p:path="/3D/Objects/${name.replace("&","&amp;")}.model"/></components></object>""" } +
                    "</resources><build>" + (2..4).joinToString("") { "<item objectid=\"$it\"/>" } + "</build></model>")
                entry("Metadata/model_settings.config","<config>" + (2..4).joinToString("") { "<object id=\"$it\"><metadata key=\"extruder\" value=\"1\"/></object>" } +
                    "<plate><metadata key=\"plater_id\" value=\"1\"/>" + (2..4).joinToString("") {
                    "<model_instance><metadata key=\"object_id\" value=\"$it\"/><metadata key=\"instance_id\" value=\"0\"/></model_instance>" } + "</plate></config>")
            }
            val target = context.assets.open("creator-target.json").bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
            val saved = CreatorArchive.convert(input,target,job).file
            assertEquals(listOf(0f,20f,40f),ProjectReader.inspectFile(saved).plates.single().objects.map { it.initial.l })
            ZipFile(saved).use { zip ->
                val files = zip.entries().toList().map { it.name }
                assertEquals((1..3).map { "3D/Objects/object_$it.model" },files.filter { it.startsWith("3D/Objects/") })
                for (file in files) assertFalse(file,zip.getInputStream(zip.getEntry(file)).reader().readText().contains("frog"))
                val links = zip.getInputStream(zip.getEntry("3D/_rels/3dmodel.model.rels")).reader().readText()
                assertEquals((1..3).toList(),Regex("object_([0-9])[.]model").findAll(links).map { it.groupValues[1].toInt() }.toList())
            }
        } finally { check(job.deleteRecursively()) }
    }

    fun testSplitSharedMeshAndPlateSpecificRecipes() {
        val context = instrumentation.targetContext
        if (!CreatorExport.available(context)) return
        val job = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(),"split-").toFile()
        try {
            val input = java.io.File(job,"source.3mf")
            ZipOutputStream(input.outputStream()).use { zip ->
                fun entry(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                entry("Metadata/project_settings.config", """{
                    "filament_type":["PLA","PLA","PLA","PLA","PLA","PLA"],
                    "filament_colour":["#FFFFFF","#FF0000","#0000FF","#00FF00","#000000","#8844AA"],
                    "filament_is_mixed":["0","0","0","0","0","1"],
                    "filament_mixed_components":["","","","","","2,3"],
                    "filament_mixed_sublayer_ratios":["","","","","","0.4,0.6"]
                }""")
                val move = "1 0 0 0 1 0 0 0 1 307.2 0 0"
                fun obj(id: Int) = """<object id="$id"><mesh><vertices>
                    <vertex x="10" y="10" z="0"/><vertex x="12" y="10" z="0"/>
                    <vertex x="10" y="12" z="5"/></vertices>
                    <triangles><triangle v1="0" v2="1" v3="2"/></triangles></mesh></object>"""
                entry("3D/3dmodel.model", """<model><resources>${(1..4).joinToString("") { obj(it) }}</resources>
                    <build><item objectid="1"/><item objectid="4"/>
                    <item objectid="4" transform="$move"/><item objectid="2" transform="$move"/>
                    <item objectid="3" transform="$move"/></build></model>""")
                fun instance(id: Int, index: Int = 0) = """<model_instance>
                    <metadata key="instance_id" value="$index"/><metadata key="object_id" value="$id"/>
                    </model_instance>"""
                entry("Metadata/model_settings.config", """<config>
                    <object id="1"><metadata key="extruder" value="1"/></object>
                    <object id="2"><metadata key="extruder" value="6"/><text_info text="Private words" font_name="Arial"/></object>
                    <object id="3"><metadata key="extruder" value="5"/></object>
                    <object id="4"><metadata key="extruder" value="4"/></object>
                    <plate><metadata key="plater_id" value="1"/>${instance(1)}${instance(4)}</plate>
                    <plate><metadata key="plater_id" value="2"/>${instance(4,1)}${instance(2)}${instance(3)}</plate>
                    <assemble><assemble_item object_id="4" instance_id="1" transform="$move"/></assemble>
                    </config>""")
            }
            val target = context.assets.open("creator-target.json").bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject
            }
            val project = ProjectReader.inspectFile(input)
            val index = ZipFile(input).use { CreatorArchive.index(it,project) }
            assertTrue(runCatching { index.plan(null) }.exceptionOrNull() is ToolLimit)
            assertEquals(listOf(1,2),listOf(1,4).map(index.plan(1)::id))
            assertEquals(listOf(1,2,3,4,5),(2..6).map(index.plan(2)::id))
            val saved = CreatorArchive.rebuild(input,project,target,job,routes(project,2 to 4,3 to 3,4 to 2,5 to 1),2)
            val output = ProjectReader.inspectFile(saved.file)
            val plate = output.plates.single()
            assertEquals(1,plate.number)
            assertEquals(3,plate.objects.size)
            assertTrue(plate.objects.all { it.initial.l == 10f })
            assertEquals(setOf(1,2,5),plate.colors)
            assertEquals(listOf(4,3),output.mixes.single().recipe!!.ids)
            ZipFile(saved.file).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("Metadata/model_settings.config")).reader().readText()
                assertTrue(xml.contains("""object_id="4" instance_id="0" """))
                assertTrue(xml.contains("""key="filament_maps" value="1 2 3 4 4" """.trim()))
                assertFalse(xml.contains("307.2"))
                // What was typed for raised text only matters in an editor.
                assertFalse(xml.contains("text_info") || xml.contains("Private words"))
            }

            // Drag one copy of a shared mesh and leave out a model. Both have to reach the file.
            val second = project.plates[1]
            second.edit { second.objects[0].move(5f,7f); second.objects[2].on = false }
            val edited = index.on(project.frozen())
            assertEquals(listOf(2,3,4),edited.plan(2).colors.map { it.id })
            val one = CreatorArchive.rebuild(input,project,target,job,null,2)
            assertTrue(one.notes.toString(),one.notes.any { it.startsWith("Left out 1 model ") } && one.notes.any { it.startsWith("Moved 1 model ") })
            val left = ProjectReader.inspectFile(one.file).plates.single()
            assertEquals(listOf(15f to 17f,10f to 10f),left.objects.map { it.initial.l to it.initial.b })
            // Without that model four colors are left, so the whole project fits too.
            val whole = ProjectReader.inspectFile(CreatorArchive.rebuild(input,project,target,job).file)
            assertEquals(listOf(2,2),whole.plates.map { it.objects.size })
            assertEquals(listOf(10f,10f,15f,10f),whole.plates.flatMap { it.objects }.map { it.initial.l })
            ZipFile(one.file).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("Metadata/model_settings.config")).reader().readText()
                assertEquals(2,xml.split("<model_instance>").size-1)
                assertFalse(xml.contains("""<object id="3">"""))
            }
            // Turn, resize and copy it. The copies are more of the same object, and every plate stays readable.
            second.edit { second.turn(setOf(second.objects[0]),90f); second.resize(setOf(second.objects[0]),2f) }
            second.edit { second.duplicate(setOf(second.objects[0]))!! }
            val copied = second.objects.last()
            second.edit { second.turn(setOf(copied),45f) }
            val layout = second.printing.map { it.bounds }
            assertEquals(3,layout.size)
            for (number in listOf(2,null)) {
                val made = CreatorArchive.rebuild(input,project,target,job,null,number)
                for (text in listOf("Turned 2 models.","Resized 2 models.","Copied 1 model.")) assertTrue(made.notes.toString(),text in made.notes)
                val read = ProjectReader.inspectFile(made.file).plates.last().objects.map { it.bounds }
                // The writer puts a copy right after its original.
                for ((want,got) in listOf(layout[0],layout[2],layout[1]).zip(read)) assertTrue("$number $want $got",
                    listOf(want.l-got.l,want.b-got.b,want.r-got.r,want.t-got.t,want.height-got.height).all { kotlin.math.abs(it) < .03f })
                ZipFile(made.file).use { zip ->
                    val xml = zip.getInputStream(zip.getEntry("Metadata/model_settings.config")).reader().readText()
                    val ids = Regex("""key="object_id" value="4"/>.*?key="instance_id" value="([0-9]+)"""",RegexOption.DOT_MATCHES_ALL).findAll(xml).map { it.groupValues[1] }.toList()
                    assertEquals(if (number == null) listOf("0","1","2") else listOf("0","1"),ids)
                }
            }
            second.undo(); second.undo(); second.undo()
            second.edit { second.objects.forEach { it.on = false } }
            assertTrue(runCatching { index.on(project.frozen()).plan(2) }.exceptionOrNull() is NothingToPrint)
            assertEquals(1,index.on(project.frozen()).plan(1).selection!!.number)

            // A model that the author already turned off opens as off and can be turned on.
            val quiet = java.io.File(job,"quiet.3mf")
            ZipFile(input).use { from -> ZipOutputStream(quiet.outputStream()).use { zip ->
                for (part in from.entries()) {
                    zip.putNextEntry(ZipEntry(part.name))
                    zip.write(from.getInputStream(part).reader().readText()
                        .replace("""<item objectid="3" ""","""<item objectid="3" printable="0" """).toByteArray())
                    zip.closeEntry()
                }
            } }
            val author = ProjectReader.inspectFile(quiet)
            assertEquals(listOf(true,true,false),author.plates[1].objects.map { it.on })
            assertEquals(4,ProjectReader.inspectFile(CreatorArchive.convert(quiet,target,job).file).plates.sumOf { it.objects.size })
            author.plates[1].edit { author.plates[1].objects[2].on = true }
            val shown = ZipFile(quiet).use { CreatorArchive.index(it,author) }
            assertTrue(runCatching { shown.plan(null) }.exceptionOrNull() is ToolLimit)
        } finally {
            check(job.deleteRecursively())
        }
    }

    fun testLocalConversionAndCleanup() {
        val context = instrumentation.targetContext
        if (android.os.Build.VERSION.SDK_INT < 29 || !CreatorExport.available(context)) return
        val resolver = context.contentResolver
        val input = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING,1)
            put(MediaStore.MediaColumns.DISPLAY_NAME,"Footsy-test-" + System.nanoTime() + ".3mf")
            put(MediaStore.MediaColumns.MIME_TYPE,"model/3mf")
        }))
        val original = fixture()
        try {
            resolver.openOutputStream(input)!!.use { it.write(original) }
            val (project, export) = CreatorExport.inspect(context,input)
            requireNotNull(export)
            assertEquals(listOf(2,3),export.slots.map { it.id })
            export.extras = Extras(Extras.Brim.WIDE, Extras.Support.PLATE)
            val saved = export.save(context,project,routes(project,2 to 4, 3 to 1))
            try {
                assertFalse(saved.location == input)
                assertTrue(resolver.openInputStream(input)!!.use { original.contentEquals(it.readBytes()) })
                resolver.query(saved.location, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),null,null,null)!!.use {
                    assertTrue(it.moveToFirst())
                    assertTrue(it.getString(0),it.getString(0).endsWith(".3mf"))
                }
                resolver.openInputStream(saved.location)!!.use { bytes ->
                    ProjectReader.withSnapshot(bytes,context.cacheDir) { file ->
                        val converted = ProjectReader.inspectFile(file)
                        assertEquals(setOf(5),converted.plates.single().colors)
                        assertEquals(listOf("#0000FF","#808080","#808080","#FF0000"),converted.physical.map { it.hex })
                        assertEquals(listOf(4,1),converted.mixes.single().recipe!!.ids)
                        ZipFile(file).use { zip ->
                            assertNull(zip.getEntry("Metadata/plate_1.gcode"))
                            for (entry in zip.entries()) {
                                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                                assertFalse(text.contains("UNTRUSTED"))
                                // The choice also replaces what the file says for a single model.
                                if (entry.name == "Metadata/model_settings.config") {
                                    assertTrue(text.contains("wall_loops"))
                                    assertFalse(text.contains("brim_type") || text.contains("enable_support"))
                                }
                                if (entry.name == "Metadata/project_settings.config") {
                                    val config = JsonParser.parseString(text).asJsonObject
                                    assertEquals(listOf("1","2","3","4","4"),config["filament_map"].asJsonArray.map { it.asString })
                                    assertEquals("1",config["support_filament"].asString)
                                    assertEquals("3",config["wall_loops"].asString)
                                    assertEquals(listOf("outer_only","10","1","tree(auto)","1"),listOf("brim_type","brim_width",
                                        "enable_support","support_type","support_on_build_plate_only").map { config[it].asString })
                                    assertEquals("",config["change_filament_gcode"].asString)
                                    assertEquals("220",config["nozzle_temperature"].asJsonArray[0].asString)
                                }
                            }
                        }
                    }
                }
            } finally {
                assertEquals(1,resolver.delete(saved.location,null,null))
            }
        } finally {
            assertEquals(1,resolver.delete(input,null,null))
        }
    }
}
