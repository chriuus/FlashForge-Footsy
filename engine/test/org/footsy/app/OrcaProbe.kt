@file:Suppress("DEPRECATION")
package org.footsy.app

import android.os.Bundle
import android.test.InstrumentationTestCase
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.system.measureTimeMillis

/** Developer-only smoke test. The optional private reference must be staged separately. */
class OrcaProbe : InstrumentationTestCase() {
    private external fun slice(directory: String, reference: Boolean, plate: Int, rows: Int, instances: Int)

    /** Conversion has a separate entry point. Nothing here invokes the native slicer. */
    fun testConvertOriginal() {
        val cache = instrumentation.targetContext.cacheDir
        val ticket = File(cache, "convert.txt")
        if (!ticket.exists()) return
        val fields = ticket.readText().trim().split(" ")
        val (inputHash, targetHash) = fields
        val input = File(cache, "convert.3mf")
        val target = File(cache, "target.json")
        require(input.length() in 1L..(128L shl 20) && target.length() in 1L..(1L shl 20))
        verify(input, inputHash)
        verify(target, targetHash)
        val job = File(cache, "convert-work")
        require(job.mkdir())
        try {
            val result: CreatorArchive.Result
            val elapsed = measureTimeMillis {
                result = CreatorArchive.convert(input, JsonParser.parseString(target.readText()).asJsonObject, job,
                    plate = fields.getOrNull(2)?.toInt())
            }
            val output = File(cache, "converted.3mf")
            require(!output.exists() && result.file.renameTo(output))
            report("Converted ms=$elapsed bytes=${output.length()} physical=${result.physical} mixed=${result.mixes}")
            report(result.notes.joinToString(", "))
        } finally {
            check(job.deleteRecursively())
        }
    }

    private fun verify(file: File, digest: String) {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buf = ByteArray(65536)
            while (true) {
                val n = stream.read(buf)
                if (n == -1) break
                sha.update(buf, 0, n)
            }
        }
        require(sha.digest().joinToString("") { "%02x".format(it) } == digest)
    }

    fun testConvertedPlate() {
        val cache = instrumentation.targetContext.cacheDir
        val request = File(cache, "orca-test.txt")
        if (!request.isFile) return
        val (digest, number) = request.readText().trim().split(" ")
        val job = File(cache, "orca-probe")
        assertTrue(job.mkdir())
        try {
            val file = File(cache, "orca-test.3mf")
            require(file.length() in 1L..(128L shl 20))
            val copy = file.copyTo(File(job, "project.3mf"))
            verify(copy, digest)
            ZipFile(copy).use { zip ->
                val allowed = setOf("[Content_Types].xml", "_rels/.rels", "3D/3dmodel.model",
                    "3D/_rels/3dmodel.model.rels", "Metadata/project_settings.config",
                    "Metadata/model_settings.config")
                require(zip.entries().asSequence().all {
                    it.name in allowed || it.name.matches(Regex("3D/Objects/[A-Za-z0-9_.-]+[.]model"))
                })
                require(allowed.all { zip.getEntry(it) != null })
            }
            val (rows, instances, mixes, sublayers) = inspectFixture(copy, job, number.toInt())
            // Reclaim the independent validation mesh before the native slice.
            System.gc()
            System.loadLibrary("footsy_orca")
            val elapsed = measureTimeMillis {
                slice(job.absolutePath, false, number.toInt(), rows, instances)
            }
            val output = File(job, "plate.gcode")
            require(output.length() in 1024L..(512L shl 20))
            val footer = java.io.RandomAccessFile(output, "r").use {
                val bytes = ByteArray(minOf(it.length(), 524288L).toInt())
                it.seek(it.length() - bytes.size)
                it.readFully(bytes)
                bytes.decodeToString()
            }
            require("; CONFIG_BLOCK_START" in footer && "; CONFIG_BLOCK_END" in footer)
            if (sublayers) require("; enable_mixed_color_sublayer = 1" in footer)
            if (mixes > 0) require("; filament_mixed_components = " in footer)
            require(output.renameTo(File(cache, "orca-test.gcode")))
            report("Orca plate=$number ms=$elapsed bytes=" + File(cache, "orca-test.gcode").length())
        } finally {
            check(job.deleteRecursively())
        }
    }

    private data class Fixture(val rows: Int, val instances: Int, val mixes: Int, val sublayers: Boolean)

    private fun inspectFixture(copy: File, job: File, number: Int): Fixture {
        val project = copy.inputStream().use { ProjectReader.inspect(it, job) }
        require(!project.previewError && project.physical.size in 1..4)
        val plate = project.plates.single { it.number == number }
        report("Inspected rows=${project.rows.size} mixed=${project.mixes.size} " +
            "gradients=${project.gradients} sublayers=${project.sublayers}")
        return Fixture(project.rows.size, plate.objects.size, project.mixes.size, project.sublayers)
    }

    private fun report(message: String) =
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", message + "\n") })

    fun testCube() = runCube(false)
    fun testReference() = runCube(true)

    private fun runCube(reference: Boolean) {
        val cache = instrumentation.targetContext.cacheDir
        val job = File(cache, "orca-probe")
        if (reference && !File(cache, "orca-reference.json").isFile) return
        assertTrue(job.mkdir())
        try {
            if (reference) File(cache, "orca-reference.json").copyTo(File(job, "reference.json"))
            System.loadLibrary("footsy_orca")
            val elapsed = measureTimeMillis { slice(job.absolutePath, reference, 0, 1, 1) }
            val gcode = File(job, "cube.gcode")
            assertTrue(gcode.length() in 10000L..16000000L)
            val lines = gcode.readLines()
            val layers = lines.count { it.trim() == ";LAYER_CHANGE" }
            assertEquals(125, layers)
            assertTrue(lines.any { it.startsWith("; generated by OrcaSlicer") })
            assertTrue(lines.any { it.startsWith("G1 X") && " E" in it })
            if (reference) {
                assertEquals(1, lines.count { it.trim() == "SET_PRINT_STATS_INFO TOTAL_LAYER=125" })
                assertEquals((1..125).toList(), lines.mapNotNull {
                    it.substringAfter("SET_PRINT_STATS_INFO CURRENT_LAYER=", "").trim().toIntOrNull()
                })
                assertTrue(lines.any { it.startsWith("EXCLUDE_OBJECT_DEFINE ") })
                assertTrue(lines.any { it.startsWith("M83") })
                assertFalse(lines.any { it.startsWith("M82") })
                assertTrue(lines.any { "CONFIG_BLOCK_START" in it })
                assertTrue(lines.any { "CONFIG_BLOCK_END" in it })
                val output = File(cache, "orca-reference.gcode")
                gcode.copyTo(output)
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("stream", "Orca cube reference=$reference layers=$layers ms=$elapsed bytes=" +
                    gcode.length() + "\n")
            })
        } finally {
            check(job.deleteRecursively())
        }
    }
}
