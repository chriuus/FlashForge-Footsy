@file:Suppress("DEPRECATION")
package org.footsy.app

import android.content.ContextWrapper
import android.test.InstrumentationTestCase
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Works in a folder of its own, so the models on the device stay. */
class RecentsTest : InstrumentationTestCase() {
    private lateinit var folder: File
    private lateinit var recents: Recents

    override fun setUp() {
        super.setUp()
        folder = File(instrumentation.targetContext.cacheDir, "recents-test-" + System.nanoTime())
        recents = Recents(object : ContextWrapper(instrumentation.targetContext) { override fun getFilesDir() = folder })
    }
    override fun tearDown() { folder.deleteRecursively(); super.tearDown() }

    fun testKeepsTheLastModelsOnce() {
        val first = recents.add("same".byteInputStream(), "My_frog.3mf")
        assertEquals("My frog", first.name)
        assertEquals("same", first.file.readText())
        assertEquals(first.id, recents.add("same".byteInputStream(), "Frog again.3mf").id)
        assertEquals(listOf("Frog again"), recents.list().map { it.name })
        for (i in 1..13) { Thread.sleep(5); recents.add("file $i".byteInputStream(), "Model $i.3mf") }
        assertEquals((13 downTo 2).map { "Model $it" }, recents.list().map { it.name })
        assertNull(recents.find(first.id))
        recents.list().first().remove()
        assertEquals(11, recents.list().size)
    }

    fun testABrokenOrHugeCopyLeavesNothingBehind() {
        fun fails(input: InputStream) {
            try { recents.add(input, "x.3mf"); fail() } catch (_: IOException) { }
            assertEquals(0, File(folder, "models").listFiles()!!.size)
        }
        fails(object : InputStream() {
            var left = 100
            override fun read(): Int = if (left-- > 0) 1 else throw IOException("Connection lost")
        })
        fails(object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        })
        assertTrue(recents.list().isEmpty())
    }
}
