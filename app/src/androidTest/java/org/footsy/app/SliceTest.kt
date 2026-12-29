@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.ContentValues
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.test.InstrumentationTestCase
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Generated cubes through the same service the button uses. Skipped without the local ARM64 engine. */
class SliceTest : InstrumentationTestCase() {
    private val context get() = instrumentation.targetContext

    private fun cube(id: Int, x: Int, size: Int, width: Int) = buildString {
        append("<object id=\"$id\"><mesh><vertices>")
        for (z in listOf(0, size)) for ((dx, dy) in listOf(0 to 0, width to 0, width to size, 0 to size))
            append("<vertex x=\"${x + dx}\" y=\"${100 + dy}\" z=\"$z\"/>")
        append("</vertices><triangles>")
        for (t in listOf("0 2 1", "0 3 2", "4 5 6", "4 6 7", "0 1 5", "0 5 4", "1 2 6", "1 6 5", "2 3 7", "2 7 6", "3 0 4", "3 4 7")) {
            val (a, b, c) = t.split(" ")
            append("<triangle v1=\"$a\" v2=\"$b\" v3=\"$c\"/>")
        }
        append("</triangles></mesh></object>")
    }

    private fun withUri(write: (java.io.OutputStream) -> Unit, block: (Project, CreatorExport) -> Unit) {
        val resolver = context.contentResolver
        val uri: Uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Footsy-test-" + System.nanoTime() + ".3mf")
            put(MediaStore.MediaColumns.MIME_TYPE, "model/3mf")
        }))
        try {
            resolver.openOutputStream(uri)!!.use(write)
            val (project, export) = CreatorExport.inspect(context, uri)
            block(project, requireNotNull(export))
        } finally {
            clear()
            assertEquals(1, resolver.delete(uri, null, null))
        }
    }

    private fun withProject(colors: Int, size: Int = 10, layer: String = "0.2", block: (Project, CreatorExport) -> Unit) {
        withUri({ out ->
            ZipOutputStream(out).use { zip ->
                fun entry(path: String, value: String) {
                    zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry()
                }
                val ids = 1..colors
                entry("Metadata/project_settings.config", """{"filament_type":[${ids.joinToString { "\"PLA\"" }}],
                    "filament_colour":[${ids.joinToString { "\"#11223$it\"" }}],"layer_height":"$layer"}""")
                entry("3D/3dmodel.model", "<model><resources>" + ids.joinToString("") { cube(it, if (colors > 4) 76 + 24 * it else 60 + 40 * it, size, size / minOf(it, 4)) } +
                    "</resources><build>" + ids.joinToString("") { "<item objectid=\"$it\"/>" } + "</build></model>")
                entry("Metadata/model_settings.config", "<config>" + ids.joinToString("") {
                    "<object id=\"$it\"><metadata key=\"extruder\" value=\"$it\"/></object>" } +
                    "<plate><metadata key=\"plater_id\" value=\"1\"/>" + ids.joinToString("") {
                    """<model_instance><metadata key="object_id" value="$it"/><metadata key="instance_id" value="0"/>
                       <metadata key="identify_id" value="${it + 10}"/></model_instance>""" } + "</plate></config>")
            }
        }, block)
    }

    private fun clear() = instrumentation.runOnMainSync { SliceJobs.clear(context) }
    private fun cancel() = instrumentation.runOnMainSync { SliceJobs.cancel() }

    private fun start(project: Project, export: CreatorExport, vararg tools: Int) = instrumentation.runOnMainSync {
        begin(project, export, ToolChoice(tools.indices.associate { tools[it] to export.slots[it].hex },
            export.slots.indices.associate { export.slots[it].id to Blend.of(tools[it]) }))
    }
    private fun begin(project: Project, export: CreatorExport, choice: ToolChoice, filaments: Map<Int, Filaments.Profile> = emptyMap()) =
        SliceJobs.start(context, SliceJobs.Input(export, project, export.selected.plate, export.selected.plate ?: 1, choice, filaments, export.extras))

    private fun await(seconds: Int = 90): SliceJobs.State {
        val end = SystemClock.uptimeMillis() + seconds * 1000
        while (SliceJobs.working) {
            check(SystemClock.uptimeMillis() < end) { "Timed out" }
            SystemClock.sleep(50)
        }
        // Every slice in every test has to pass the safety check.
        (SliceJobs.state as? SliceJobs.Done)?.let {
            // A refused file is kept for a closer look, next to the staged model.
            if (!it.check.passed) it.gcode.copyTo(java.io.File(context.cacheDir, "slice-fixture-refused.gcode"), true)
            assertTrue(it.check.problems.toString(), it.check.passed)
            // The picture is part of the checked file.
            assertNotNull(it.picture)
            assertTrue(it.gcode.useLines { lines -> lines.take(2000).count { l -> l.startsWith("; thumbnail begin ") } } >= 1)
        }
        return SliceJobs.state!!
    }

    private fun slice(project: Project, export: CreatorExport, vararg tools: Int): SliceReport {
        start(project, export, *tools)
        val state = await()
        assertTrue(state.toString(), state is SliceJobs.Done)
        return (state as SliceJobs.Done).report
    }

    fun testChosenToolsReachTheSlicedFile() {
        if (!SliceEngine.available(context)) return
        withProject(2) { project, export ->
            for (tools in listOf(intArrayOf(1, 2), intArrayOf(2, 1), intArrayOf(4, 2), intArrayOf(3, 4))) {
                val r = slice(project, export, *tools)
                assertEquals(50, r.layers)
                val paths = LayerPaths.open((SliceJobs.state as SliceJobs.Done).paths!!)
                assertEquals(r.layers, paths.layers)
                val top = (SliceJobs.state as SliceJobs.Done).gcode.readLines().last { it.startsWith(";Z:") }.drop(3).toFloat()
                assertEquals(top, paths.height(49), .01f)
                assertEquals(tools.toSet(), (0 until 50).flatMap { paths.rows(it) }.toSet())
                assertEquals("tools ${tools.toList()}", tools.map { it - 1 }.toSet(), r.tools)
                // The first color is a wider block, so a swapped assignment is visible in the weights.
                val model = r.uses.associate { it.row to it.grams - it.tower }
                assertEquals("tools ${tools.toList()}", tools.toSet(), model.keys)
                assertTrue("tools ${tools.toList()} $model", model.getValue(tools[0]) > model.getValue(tools[1]))
                assertTrue(r.heatCommands > 0 && !r.outside && !r.collision && r.seconds > 0)
            }
        }
    }

    fun testSingleColorOnEachTool() {
        if (!SliceEngine.available(context)) return
        withProject(1) { project, export ->
            for (tool in 1..4) assertEquals(listOf(tool), slice(project, export, tool).uses.map { it.row })
        }
    }

    fun testSharedToolPrintsBothColors() {
        if (!SliceEngine.available(context)) return
        withProject(6, 12) { project, export ->
            assertEquals(6, export.slots.size)
            val choice = export.choice!!
            assertEquals(4, choice.used.size)
            assertEquals(2, choice.changed(project.rows).size)
            instrumentation.runOnMainSync { begin(project, export, choice) }
            val state = await()
            assertTrue(state.toString(), state is SliceJobs.Done)
            val r = (state as SliceJobs.Done).report
            assertEquals(setOf(0, 1, 2, 3), r.tools)
            assertTrue(!r.outside && !r.collision)
            // Combined colors are one filament: never select the tool in use, and no tool twice in a layer.
            var current = ""
            var visited = mutableSetOf<String>()
            for (line in state.gcode.readLines()) {
                if (line.startsWith(";LAYER_CHANGE")) visited = mutableSetOf(current)
                if (Regex("T[0-9]+.*").matches(line)) {
                    current = line.substring(0, 2)
                    assertTrue("needless $current", visited.add(current))
                }
            }
            // Every block is still there, including the ones that share a tool.
            val paths = LayerPaths.open(state.paths!!)
            val shell = paths.shell()
            assertTrue("${shell.left} ${shell.right}", shell.left < 101 && shell.right >= 5 * 24 + 100)
            assertEquals(shell.data.capacity() / LayerPaths.RECORD, shell.ends.last())
        }
    }

    fun testCancelThenSliceAgain() {
        if (!SliceEngine.available(context)) return
        // Fine layers keep the job alive long enough to interrupt it. The file asks for less than the printer allows.
        withProject(4, 38, "0.05") { project, export ->
            start(project, export, 1, 2, 3, 4)
            val end = SystemClock.uptimeMillis() + 30000
            while (((SliceJobs.state as? SliceJobs.Working)?.percent ?: 100) == 0 && SystemClock.uptimeMillis() < end)
                SystemClock.sleep(10)
            cancel()
            val before = SystemClock.uptimeMillis()
            assertEquals(SliceJobs.Canceled, await(6))
            android.util.Log.i("FootsyTest", "cancel ms=" + (SystemClock.uptimeMillis() - before))
            assertTrue(SliceJobs.root(context).list().orEmpty().isEmpty())
            val began = SystemClock.uptimeMillis()
            assertTrue(slice(project, export, 1, 2, 3, 4).layers in 460..480)
            android.util.Log.i("FootsyTest", "full slice ms=" + (SystemClock.uptimeMillis() - began))
        }
    }

    fun testSlicerCrashIsContained() {
        if (!SliceEngine.available(context)) return
        withProject(4, 38, "0.05") { project, export ->
            start(project, export, 1, 2, 3, 4)
            val end = SystemClock.uptimeMillis() + 30000
            while (((SliceJobs.state as? SliceJobs.Working)?.percent ?: 100) == 0 && SystemClock.uptimeMillis() < end)
                SystemClock.sleep(10)
            val manager = context.getSystemService(android.app.ActivityManager::class.java)
            val slicer = manager.runningAppProcesses.single { it.processName.endsWith(":slicer") }
            assertTrue(slicer.pid != android.os.Process.myPid())
            android.os.Process.killProcess(slicer.pid)
            assertTrue(await(6) is SliceJobs.Failed)
            assertTrue(SliceJobs.root(context).list().orEmpty().isEmpty())
            assertTrue(slice(project, export, 1, 2, 3, 4).layers in 460..480)
        }
    }

    fun testEditedLayoutReachesTheSlicedFile() {
        if (!SliceEngine.available(context)) return
        withProject(3, 12) { project, export ->
            val plate = project.plates.single()
            plate.edit { plate.objects[0].move(-20f, 60f); plate.objects[1].on = false }
            assertEquals(3, export.slots.size)
            val next = export.rematch(project.frozen(), setOf(1))
            instrumentation.runOnMainSync { export.apply(next, project) { mapOf(3 to it.slots[0].hex) } }
            assertEquals(listOf(1, 3), export.slots.map { it.id })
            assertEquals(3, export.choice!!.blends.getValue(1).tool)
            instrumentation.runOnMainSync { begin(project, export, export.choice!!) }
            // An edit during the job does not reach it and makes the result outdated.
            instrumentation.runOnMainSync { assertTrue(SliceJobs.input!!.fits(project)); plate.undo(); assertFalse(SliceJobs.input!!.fits(project)) }
            val state = await()
            assertTrue(state.toString(), state is SliceJobs.Done)
            assertEquals(export.choice!!.used.map { it - 1 }.toSet(), (state as SliceJobs.Done).report.tools)
            val paths = LayerPaths.open(state.paths!!)
            for (layer in listOf(1, 20, 40)) {
                val data = paths.records(layer)
                fun at(i: Int) = (data.getShort(i).toInt() and 65535) / 256f
                val walls = (0 until paths.count(layer)).map { it * LayerPaths.RECORD }.filter { data.get(it + 15).toInt() in 1..2 }
                fun seen(x: ClosedFloatingPointRange<Float>, y: ClosedFloatingPointRange<Float>) = walls.count { at(it) in x && at(it + 2) in y }
                assertTrue("moved", seen(79f..93f, 159f..173f) > 0)
                assertTrue("kept", seen(179f..185f, 99f..113f) > 0)
                assertEquals("old place", 0, seen(99f..113f, 99f..113f))
                assertEquals("off", 0, seen(139f..147f, 99f..113f))
            }
        }
    }

    fun testTurnedResizedAndCopiedModelsReachTheSlicedFile() {
        if (!SliceEngine.available(context)) return
        withProject(2, 12) { project, export ->
            val plate = project.plates.single()
            val (wide, thin) = plate.objects
            // The second block is 12 mm deep, 6 mm wide and lies the other way after a quarter turn.
            plate.edit { plate.turn(setOf(thin), 90f) }
            plate.edit { plate.resize(setOf(wide), 1.5f) }
            lateinit var copy: Placement
            plate.edit { copy = plate.duplicate(setOf(wide))!!.single() }
            plate.edit { plate.turn(setOf(copy), 45f) }
            assertNull(plate.warning())
            start(project, export, 1, 2)
            instrumentation.runOnMainSync { assertTrue(SliceJobs.input!!.fits(project)); plate.undo(); assertFalse(SliceJobs.input!!.fits(project)); plate.redo(); assertTrue(SliceJobs.input!!.fits(project)) }
            val state = await()
            assertTrue(state.toString(), state is SliceJobs.Done)
            val done = state as SliceJobs.Done
            assertTrue(done.printable)
            // The larger ones are 18 mm tall.
            assertEquals(90, done.report.layers)
            val paths = LayerPaths.open(done.paths!!)
            fun boxes(layer: Int): List<FloatArray> = plate.printing.map { model ->
                val data = paths.records(layer)
                val b = model.bounds
                val box = floatArrayOf(999f, 999f, -999f, -999f)
                for (i in 0 until paths.count(layer)) {
                    val at = i * LayerPaths.RECORD
                    if (data.get(at + 15).toInt() !in 1..2) continue
                    val x = (data.getShort(at).toInt() and 65535) / 256f; val y = (data.getShort(at + 2).toInt() and 65535) / 256f
                    if (x < b.l - 1 || x > b.r + 1 || y < b.b - 1 || y > b.t + 1) continue
                    box[0] = minOf(box[0], x); box[1] = minOf(box[1], y); box[2] = maxOf(box[2], x); box[3] = maxOf(box[3], y)
                }
                box
            }
            // The outer wall runs half a line inside of the model, where the plate shows it.
            for ((model, box) in plate.printing.zip(boxes(20))) with(model.bounds) {
                for ((want, got) in listOf(l to box[0], b to box[1], r to box[2], t to box[3]))
                    assertEquals("$this ${box.toList()}", want, got, .75f)
            }
            assertEquals("the thin block ends at 12 mm", 999f, boxes(75)[1][0])
            assertTrue(boxes(75)[0][0] < 999f && boxes(75)[2][0] < 999f)
            // The printer has to know every copy by its own name to be able to skip one.
            val names = done.gcode.useLines { lines -> lines.filter { it.startsWith("EXCLUDE_OBJECT_DEFINE") }.map { Regex("NAME=([^ ]+)").find(it)!!.groupValues[1] }.toSet() }
            assertEquals(names.toString(), 3, names.size)
        }
    }

    /** A shallow funnel needs supports. Orca makes them, and the brim, exactly when they are chosen. */
    fun testBrimAndSupportsReachOrca() {
        if (!SliceEngine.available(context)) return
        withUri({ out ->
            ZipOutputStream(out).use { zip ->
                fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
                fun ring(half: Int, z: Int) = listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).joinToString("") { (x, y) ->
                    "<vertex x=\"${128 + x * half}\" y=\"${128 + y * half}\" z=\"$z\"/>" }
                entry("Metadata/project_settings.config", """{"filament_type":["PLA"],"filament_colour":["#112231"],"layer_height":"0.2"}""")
                entry("3D/3dmodel.model", "<model><resources>" + cube(1, 0, 10, 10).replace(Regex("<vertices>.*</vertices>"),
                    "<vertices>" + ring(5, 0) + ring(25, 6) + "</vertices>") + "</resources><build><item objectid=\"1\"/></build></model>")
                entry("Metadata/model_settings.config", """<config><object id="1"><metadata key="extruder" value="1"/></object><plate>
                    <metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="1"/><metadata key="instance_id" value="0"/>
                    <metadata key="identify_id" value="11"/></model_instance></plate></config>""")
            }
        }) { project, export ->
            fun made(extras: Extras): Pair<Double, Float> {
                instrumentation.runOnMainSync { export.extras = extras; begin(project, export, export.choice!!) }
                val state = await()
                assertTrue(state.toString(), state is SliceJobs.Done)
                val paths = LayerPaths.open((state as SliceJobs.Done).paths!!)
                val first = paths.records(0)
                val left = (0 until paths.count(0)).minOf { (first.getShort(it * LayerPaths.RECORD).toInt() and 65535) / 256f }
                return state.report.uses.sumOf { it.support } to left
            }
            val plain = made(Extras(Extras.Brim.NONE, Extras.Support.NONE))
            assertEquals(0.0, plain.first, 0.0)
            assertEquals(123f, plain.second, 1f)
            assertEquals(113f, made(Extras(Extras.Brim.WIDE, Extras.Support.NONE)).second, 1.5f)
            for (kind in listOf(Extras.Support.TREE, Extras.Support.PLATE, Extras.Support.NORMAL))
                assertTrue(kind.name, made(Extras(Extras.Brim.NONE, kind)).first > .05)
        }
    }

    /** Orca has to heat the bed to the user's number on every layer, with one tool and with several. */
    fun testCoolPlate() {
        if (!SliceEngine.available(context)) return
        for (colors in 1..2) withProject(colors) { project, export ->
            for (bed in listOf(38, null)) {
                instrumentation.runOnMainSync { export.extras = Extras(bed = bed); begin(project, export, export.choice!!) }
                val state = await()
                assertTrue(state.toString(), state is SliceJobs.Done && state.printable)
                val file = (state as SliceJobs.Done).gcode
                val heats = file.useLines { lines -> lines.filter { it.startsWith("M140") || it.startsWith("M190") }.map { it.substringAfter('S').substringBefore(' ').toInt() }.filter { it > 0 }.toSet() }
                val made = SlicedFor.read(file)!!
                if (bed != null) assertEquals(setOf(bed), heats) else assertTrue("$heats", heats.isNotEmpty() && 38 !in heats && 55 in heats)
                assertEquals(bed != null, made.cool)
                assertEquals(bed ?: 55, made.bed)
            }
        }
    }

    /** Orca asks for one picture at every layer, and only when the user wants them. */
    fun testTimelapse() {
        if (!SliceEngine.available(context)) return
        for (colors in 1..2) withProject(colors) { project, export ->
            for (on in listOf(true, false)) {
                instrumentation.runOnMainSync { export.extras = Extras(timelapse = on); begin(project, export, export.choice!!) }
                val state = await()
                assertTrue(state.toString(), state is SliceJobs.Done && state.printable)
                val lines = (state as SliceJobs.Done).gcode.readLines()
                val at = lines.indices.filter { lines[it] == Extras.FRAME }
                assertEquals(if (on) state.report.layers else 0, at.size)
                assertTrue(at.all { lines[it - 1].startsWith("SET_PRINT_STATS_INFO CURRENT_LAYER=") })
                assertEquals(on, state.check.timelapse)
            }
        }
    }

    /** A 20 mm cube with its own infill and a small area that the author made solid. Orca has to print what was chosen. */
    fun testInfillAndWallsReachOrca() {
        if (!SliceEngine.available(context)) return
        withUri({ out ->
            ZipOutputStream(out).use { zip ->
                fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
                entry("Metadata/project_settings.config", """{"filament_type":["PLA"],"filament_colour":["#112231"],"layer_height":"0.2","sparse_infill_density":"15%"}""")
                entry("3D/3dmodel.model", "<model><resources>" + cube(1, 100, 20, 20) + cube(2, 107, 6, 6) +
                    "<object id=\"3\"><components><component objectid=\"1\"/><component objectid=\"2\" transform=\"1 0 0 0 1 0 0 0 1 0 7 7\"/></components></object>" +
                    "</resources><build><item objectid=\"3\"/></build></model>")
                entry("Metadata/model_settings.config", """<config><object id="3"><metadata key="extruder" value="1"/>
                    <metadata key="sparse_infill_density" value="20%"/>
                    <part id="1" subtype="normal_part"><metadata key="extruder" value="1"/></part>
                    <part id="2" subtype="modifier_part"><metadata key="sparse_infill_density" value="100%"/></part></object><plate>
                    <metadata key="plater_id" value="1"/><model_instance><metadata key="object_id" value="3"/><metadata key="instance_id" value="0"/>
                    <metadata key="identify_id" value="11"/></model_instance></plate></config>""")
            }
        }) { project, export ->
            assertEquals(listOf<Any?>(2, 15, true, false, false), listOf(export.fileWalls, export.fileInfill,
                export.varies(Extras.INFILL), export.varies(Extras.WALL), export.vase))
            class Made(val grams: Double, val walls: Int, val sparse: Double, val solid: Double)
            /** Length of each kind of line in one layer, and how many walls start on the left side. */
            fun made(extras: Extras, layer: Int = 25): Made {
                instrumentation.runOnMainSync { export.extras = extras; begin(project, export, export.choice!!) }
                val state = await()
                assertTrue("$extras $state", state is SliceJobs.Done)
                val report = (state as SliceJobs.Done).report
                val paths = LayerPaths.open(state.paths!!)
                val data = paths.records(layer)
                val length = DoubleArray(256)
                val sides = mutableSetOf<Int>()
                for (at in (0 until paths.count(layer)).map { it * LayerPaths.RECORD }) {
                    val (x0, y0, x1, y1) = (0..3).map { (data.getShort(at + it * 2).toInt() and 65535) / 256.0 }
                    val role = data.get(at + 15).toInt() and 255
                    length[role] += Math.hypot(x1 - x0, y1 - y0)
                    if (role in 1..2 && Math.abs(x1 - x0) < .05 && Math.abs(y1 - y0) > 5 && x0 < 105) sides.add(Math.round(x0 * 10).toInt())
                }
                return Made(report.grams, sides.size, length[4], length[5])
            }
            val file = made(Extras())
            assertEquals(2, file.walls)
            // Layer 50 is inside the solid area, layer 25 is below it.
            assertEquals(0.0, file.solid, 0.0)
            for (n in listOf(3, 4, 6)) assertEquals(n, made(Extras(walls = n)).walls)
            val light = made(Extras(infill = 10), 50)
            val strong = made(Extras(infill = 50), 50)
            // 40 % more of about 310 mm2 in lines 0.45 mm wide. Orca also joins their ends along the walls, at any amount.
            assertEquals(275.0, strong.sparse - light.sparse, 30.0)
            assertTrue("${light.solid} ${strong.solid}", light.solid > 40 && strong.solid > 40)
            val solid = made(Extras(infill = 100))
            val hollow = made(Extras(infill = 0))
            assertEquals(0.0, solid.sparse, 0.0)
            assertEquals(0.0, hollow.sparse, 0.0)
            assertTrue("${hollow.grams} ${light.grams} ${strong.grams} ${solid.grams}",
                hollow.grams < light.grams && light.grams < strong.grams && strong.grams < solid.grams)
            // 8 cm3 of PLA weigh about 10 g.
            assertEquals(9.9, solid.grams, .6)
            for (pattern in Extras.Pattern.entries.drop(1)) for (n in listOf(15, 100))
                assertEquals("$pattern $n", n == 100, made(Extras(infill = n, pattern = pattern, walls = 3)).let { assertEquals(3, it.walls); it.solid > 100 })
        }
    }

    /** Supports and a brim next to several tools and the prime tower. Every slice has to pass the safety check in [await]. */
    fun testBrimAndSupportsWithSeveralTools() {
        if (!SliceEngine.available(context)) return
        withUri({ out ->
            ZipOutputStream(out).use { zip ->
                fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
                fun ring(x0: Int, half: Int, z: Int) = listOf(-1 to -1, 1 to -1, 1 to 1, -1 to 1).joinToString("") { (x, y) ->
                    "<vertex x=\"${x0 + x * half}\" y=\"${100 + y * half}\" z=\"$z\"/>" }
                entry("Metadata/project_settings.config", """{"filament_type":["PLA","PLA","PLA"],"filament_colour":["#112231","#112232","#112233"],"layer_height":"0.2"}""")
                entry("3D/3dmodel.model", "<model><resources>" + (1..3).joinToString("") { id ->
                    cube(id, 0, 10, 10).replace(Regex("<vertices>.*</vertices>"), "<vertices>" + ring(60 * id, 5, 0) + ring(60 * id, 18, 5) + "</vertices>") } +
                    "</resources><build>" + (1..3).joinToString("") { "<item objectid=\"$it\"/>" } + "</build></model>")
                entry("Metadata/model_settings.config", "<config>" + (1..3).joinToString("") {
                    "<object id=\"$it\"><metadata key=\"extruder\" value=\"$it\"/></object>" } + "<plate><metadata key=\"plater_id\" value=\"1\"/>" +
                    (1..3).joinToString("") { """<model_instance><metadata key="object_id" value="$it"/><metadata key="instance_id" value="0"/>
                    <metadata key="identify_id" value="${it + 10}"/></model_instance>""" } + "</plate></config>")
            }
        }) { project, export ->
            for (support in Extras.Support.entries.drop(1)) for (brim in listOf(Extras.Brim.NONE, Extras.Brim.WIDE)) {
                instrumentation.runOnMainSync { export.extras = Extras(brim, support) }
                val r = slice(project, export, 4, 1, 3)
                assertEquals("$support $brim", setOf(3, 0, 2), r.tools)
                assertTrue("$support $brim", !r.outside && !r.collision)
                assertEquals("$support $brim", support != Extras.Support.NONE, r.uses.sumOf { it.support } > .05)
            }
        }
    }

    /** Three colors in the file, but the first plate prints with one and the second with two. */
    fun testAPlateOutOfAllPlatesNeedsOnlyItsOwnTools() {
        if (!SliceEngine.available(context)) return
        withUri({ out ->
            ZipOutputStream(out).use { zip ->
                fun entry(path: String, value: String) { zip.putNextEntry(ZipEntry(path)); zip.write(value.toByteArray()); zip.closeEntry() }
                entry("Metadata/project_settings.config", """{"filament_type":["PLA","PLA","PLA"],"filament_colour":["#112231","#112232","#112233"],"layer_height":"0.2"}""")
                entry("3D/3dmodel.model", "<model><resources>" + (1..3).joinToString("") { cube(it, 60 * it, 10, 10) } + "</resources><build>" +
                    (1..3).joinToString("") { "<item objectid=\"$it\"${if (it > 1) " transform=\"1 0 0 0 1 0 0 0 1 307.2 0 0\"" else ""}/>" } + "</build></model>")
                fun plate(n: Int, ids: IntRange) = "<plate><metadata key=\"plater_id\" value=\"$n\"/>" + ids.joinToString("") {
                    """<model_instance><metadata key="object_id" value="$it"/><metadata key="instance_id" value="0"/></model_instance>""" } + "</plate>"
                entry("Metadata/model_settings.config", "<config>" + (1..3).joinToString("") {
                    "<object id=\"$it\"><metadata key=\"extruder\" value=\"$it\"/></object>" } + plate(1, 1..1) + plate(2, 2..3) + "</config>")
            }
        }) { project, export ->
            val all = export.options.single { it.plate == null }
            assertEquals(3, all.choice!!.used.size)
            for (plate in project.plates) {
                instrumentation.runOnMainSync {
                    export.selected = all
                    SliceJobs.start(context, SliceJobs.Input(export, project, null, plate.number, all.choice!!))
                }
                val state = await()
                assertTrue(state.toString(), state is SliceJobs.Done)
                val input = SliceJobs.input!!
                assertTrue(input.fits(all, emptyMap(), Extras()) && input.fits(project))
                assertEquals(plate.colors.map { all.choice!!.blends.getValue(it).tool }.toSet(), input.choice.used.toSet())
                assertEquals(input.choice.used.toSet(), (state as SliceJobs.Done).report.uses.map { it.row }.toSet())
            }
        }
    }

    fun testMixedColorAlternatesWholeLayers() {
        if (!SliceEngine.available(context)) return
        withProject(3, 12) { project, export ->
            // The third block is two layers of the first spool for each layer of the second.
            val mix = Blend(mapOf(2 to 2, 4 to 1))
            val choice = ToolChoice(mapOf(2 to "#FFFF00", 4 to "#FF0000"),
                mapOf(1 to Blend.of(2), 2 to Blend.of(4), 3 to mix), .24)
            instrumentation.runOnMainSync { begin(project, export, choice) }
            val state = await()
            assertTrue(state.toString(), state is SliceJobs.Done)
            val paths = LayerPaths.open((state as SliceJobs.Done).paths!!)
            assertTrue("${paths.layers}", paths.layers in 49..51)
            val count = mutableMapOf<Int, Int>()
            for (layer in 0 until paths.layers) {
                // Blocks start at x 100, 140 and 180. The tower and skirt are left out.
                val data = paths.records(layer)
                fun at(i: Int) = (data.getShort(i).toInt() and 65535) / 256f
                val tools = (0 until paths.count(layer)).map { it * LayerPaths.RECORD }.filter {
                    at(it) in 178f..200f && at(it + 2) in 98f..114f && data.get(it + 15).toInt() in 1..3
                }.map { data.get(it + 14).toInt() + 1 }.toSet()
                assertEquals("layer $layer uses one tool: $tools", 1, tools.size)
                count.merge(tools.single(), 1, Int::plus)
            }
            assertEquals(setOf(2, 4), count.keys)
            assertEquals(2.0, count.getValue(2).toDouble() / count.getValue(4), .15)
        }
    }

    /**
     * Optional private model staged as cache/slice-fixture.3mf. Reverses the tools to prove the assignment.
     * slice-fixture.txt can hold a layer height and spool colors, separated by spaces.
     */
    fun testStagedModel() {
        val staged = java.io.File(context.cacheDir, "slice-fixture.3mf")
        if (!SliceEngine.available(context) || !staged.exists()) return
        withUri({ out -> staged.inputStream().use { it.copyTo(out) } }) { project, export ->
            for (option in export.options.filter { it.choice != null }) {
                export.selected = option
                val name = option.plate?.toString() ?: ""
                val tuned = java.io.File(context.cacheDir, "slice-fixture.txt").takeIf { it.exists() }?.readText()?.trim()?.lines()?.first()?.split(' ')
                // One profile name per line for Tools 1 to 4, after the line with the height and colors.
                val filaments = java.io.File(context.cacheDir, "slice-fixture.txt").takeIf { it.exists() }?.readLines().orEmpty().drop(1)
                    .mapIndexedNotNull { i, name -> if (name.isBlank()) null else i + 1 to requireNotNull(export.filaments.named(name)) }.toMap()
                if (tuned != null) option.choice = option.fit(tuned.drop(1).withIndex().associate { (i, hex) -> i + 1 to hex }
                    .ifEmpty { option.suggested!!.spools }, tuned[0].toDouble())
                // Optional brim and support choice, for example "WIDE TREE".
                java.io.File(context.cacheDir, "slice-fixture-extras.txt").takeIf { it.exists() }?.readText()?.trim()?.split(' ')?.let { (brim, support) ->
                    instrumentation.runOnMainSync { export.extras = Extras(Extras.Brim.valueOf(brim), Extras.Support.valueOf(support)) } }
                val n = export.choice!!.used.size
                val began = SystemClock.uptimeMillis()
                if (export.slots.size > 4 || tuned != null) instrumentation.runOnMainSync { begin(project, export, export.choice!!, filaments) }
                else start(project, export, *IntArray(n) { n - it })
                val state = await(1500)
                // Preparing it again here shows where it stopped.
                if (state is SliceJobs.Failed) export.convert(context, project, export.choice!!, option.plate, context.cacheDir, filaments).file.delete()
                assertTrue(state.toString(), state is SliceJobs.Done)
                val turned = (state as SliceJobs.Done).report
                // Left for the offline path comparison. The harness removes it.
                state.gcode.copyTo(java.io.File(context.cacheDir, "slice-fixture$name.gcode"), true)
                state.paths!!.copyTo(java.io.File(context.cacheDir, "slice-fixture$name.paths"), true)
                export.convert(context, project, export.choice!!, option.plate, context.cacheDir, filaments).file
                    .renameTo(java.io.File(context.cacheDir, "slice-fixture$name-copy.3mf"))
                val loading = SystemClock.uptimeMillis()
                val paths = LayerPaths.open(state.paths)
                val shell = paths.shell()
                val loaded = "paths=${paths.paths} shell=${shell.ends.last()} skipped=${shell.skipped} loadMs=${SystemClock.uptimeMillis() - loading} choice=${export.choice}"
                val line = { r: SliceReport -> "layers=${r.layers} tools=${r.tools} commands=${r.toolCommands} first=${r.firstRow} " +
                    "time=${r.time} grams=${r.uses.map { it.row to "%.2f".format(it.grams) }} outside=${r.outside} " +
                    "collision=${r.collision} warnings=${r.warnings.size}" }
                instrumentation.sendStatus(2, android.os.Bundle().apply {
                    putString("stream", "\n$loaded\nTurned ${line(turned)} ms=${SystemClock.uptimeMillis() - began}\n")
                })
                // Orca writes no tool command when only Tool 1 prints. OpenCreator then starts with that tool.
                assertEquals(SliceJobs.input!!.choice.used.map { it - 1 }.toSet(), turned.tools.ifEmpty { setOf(0) })
                assertTrue(state.printable)
                val saved = Downloads.save(context, "Footsy-test-${SystemClock.uptimeMillis()}.gcode", state.gcode, state.check)
                try {
                    val shown = context.contentResolver.query(saved, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null)!!
                        .use { it.moveToFirst(); it.getString(0) to it.getLong(1) }
                    assertTrue(shown.first, shown.first.endsWith(".gcode"))
                    assertEquals(state.gcode.length(), shown.second)
                } finally { context.contentResolver.delete(saved, null, null) }
            }
        }
    }

    /** Presses the real button. Opens the app, so it only runs with a staged model. */
    fun testSaveButton() {
        val staged = java.io.File(context.cacheDir, "slice-fixture.3mf")
        if (!SliceEngine.available(context) || !staged.exists()) return
        withUri({ out -> staged.inputStream().use { it.copyTo(out) } }) { project, export ->
            instrumentation.runOnMainSync { begin(project, export, export.choice!!) }
            val done = await(300) as SliceJobs.Done
            val screen = launchActivity(context.packageName, MainActivity::class.java, null)
            try {
                lateinit var panel: SlicePanel
                fun views(v: android.view.View): List<android.view.View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
                lateinit var sheet: android.app.Dialog
                fun texts() = views(sheet.window!!.decorView).filterIsInstance<android.widget.TextView>().map { it.text.toString() }
                instrumentation.runOnMainSync { panel = SlicePanel(screen, project, export) { it() }; screen.setContentView(panel) }
                instrumentation.runOnMainSync {
                    sheet = panel.details(done, SliceJobs.input!!)
                    assertTrue(texts().toString(), texts().any { it.startsWith("Safety check passed") })
                    views(sheet.window!!.decorView).filterIsInstance<android.widget.Button>()
                        .single { it.contentDescription == context.getString(R.string.save_slice) }.performClick()
                }
                val end = SystemClock.uptimeMillis() + 20000
                while (done.saved == null && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
                instrumentation.waitForIdleSync()
                val name = requireNotNull(done.saved)
                instrumentation.runOnMainSync {
                    sheet = panel.details(done, SliceJobs.input!!)
                    assertTrue(texts().toString(), texts().any { name in it })
                    assertFalse(texts().any { context.getString(R.string.save_slice) in it })
                }
                instrumentation.sendStatus(2, android.os.Bundle().apply { putString("stream", "\n" + texts().joinToString("\n") + "\n") })
                assertEquals(1, context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    MediaStore.MediaColumns.DISPLAY_NAME + "=?", arrayOf(name)))
            } finally { instrumentation.runOnMainSync { screen.finish() } }
        }
    }
}
