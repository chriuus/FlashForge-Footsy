@file:Suppress("DEPRECATION")
package org.footsy.app

import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.os.Bundle
import android.test.InstrumentationTestCase
import java.io.File
import kotlin.system.measureNanoTime

/** Opt in by staging a project in the debug app's private cache. No model data in output. */
class RenderBench : InstrumentationTestCase() {
    fun testOfflineOrbit() {
        val cache = instrumentation.targetContext.cacheDir
        val source = File(cache,"orbit-benchmark.3mf")
        if (!source.isFile) return
        val p: Project
        val load = measureNanoTime {
            p = source.inputStream().use { ProjectReader.inspect(it,cache) }
        }
        val meshes = p.plates.first().objects.flatMap { it.parts }
        val mesh = meshes.maxBy { it.data.capacity() }
        val scan = measureNanoTime { mesh.data.hashCode() }
        val cacheByIdentity = java.util.IdentityHashMap<Mesh,Int>()
        cacheByIdentity[mesh] = 1
        val lookups = measureNanoTime { repeat(10000) { check(cacheByIdentity[mesh] == 1) } }
        report("loadMs=${load/1000000} bytes=${mesh.data.capacity()} scanMs=${scan/1000000} identityNs=${lookups/10000}")
        val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(eglInitialize(display,null,0,null,0))
        var surface = EGL_NO_SURFACE
        var context = EGL_NO_CONTEXT
        try {
            val config = arrayOfNulls<EGLConfig>(1)
            val attrs = intArrayOf(EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,0x40,
                EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_DEPTH_SIZE,24,EGL_NONE)
            check(eglChooseConfig(display,attrs,0,config,0,1,IntArray(1),0))
            surface = eglCreatePbufferSurface(display,config[0],intArrayOf(EGL_WIDTH,1080,EGL_HEIGHT,1440,EGL_NONE),0)
            context = eglCreateContext(display,config[0],EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
            check(eglMakeCurrent(display,surface,surface,context))
            val renderer = BedRenderer(p)
            renderer.onSurfaceCreated(null,null)
            renderer.onSurfaceChanged(null,1080,1440)
            val parts = meshes.map { Piece(it,0f,0f,null) }
            fun timedFrame(i: Int): Long {
                renderer.frame = Frame(parts,i*.05f,.65f,1f,512f)
                return measureNanoTime {
                    renderer.onDrawFrame(null)
                    GLES30.glFinish()
                    check(GLES30.glGetError() == GLES30.GL_NO_ERROR)
                } / 1000
            }
            val first = timedFrame(0)
            val samples = (1..21).map { timedFrame(it) }.sorted()
            report("firstUs=$first medianUs=${samples[10]} p95Us=${samples[19]}")
            val grid = SectionPlanes(p.layout,meshes.maxOf { it.bounds.height })
            val counts = mutableListOf<Int>()
            renderer.reportSection = { counts.add(it) }
            val sections = (1..9).map {
                val z = grid.center((grid.count-1)*it/10)
                renderer.frame = Frame(parts,0f,0f,1f,512f,z)
                measureNanoTime {
                    renderer.onDrawFrame(null)
                    GLES30.glFinish()
                    check(GLES30.glGetError()==GLES30.GL_NO_ERROR)
                } / 1000
            }
            assertEquals(9,counts.size)
            assertTrue(counts.all { it >= 0 } && counts.any { it > 0 })
            report("planes=${grid.count} segments=$counts medianSectionUs=${sections.sorted()[4]}")
            counts.clear()
            val wallTimes = (1..9).map {
                val z = grid.center((grid.count-1)*it/10)
                renderer.frame = Frame(parts,0f,0f,1f,512f,z,walls=true)
                measureNanoTime {
                    renderer.onDrawFrame(null)
                    GLES30.glFinish()
                    check(GLES30.glGetError()==GLES30.GL_NO_ERROR)
                } / 1000
            }
            report("walls=$counts medianWallUs=${wallTimes.sorted()[4]}")
            assertTrue(counts.size==9 && counts.all { it >= 0 } && counts.any { it > 0 })
            timedFrame(1)
        } finally {
            eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT)
            if (context != EGL_NO_CONTEXT) eglDestroyContext(display,context)
            if (surface != EGL_NO_SURFACE) eglDestroySurface(display,surface)
            eglTerminate(display)
        }
    }
    private fun report(text: String) =
        instrumentation.sendStatus(2,Bundle().apply { putString("stream",text+"\n") })
}
