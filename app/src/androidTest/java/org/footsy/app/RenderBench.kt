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
        offscreen {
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
        }
    }

    /** Opt in with cache/layers-benchmark.paths. Leaves one picture per view beside it. */
    fun testLayerFrames() {
        val cache = instrumentation.targetContext.cacheDir
        val source = File(cache,"layers-benchmark.paths")
        if (!source.isFile) return
        val paths = LayerPaths.open(source)
        val shell = paths.shell()
        offscreen {
            val renderer = LayerRenderer(intArrayOf(0x3A3A3A,0xFFFF00,0x6A00D5,0xFF0000))
            renderer.onSurfaceCreated(null,null)
            renderer.onSurfaceChanged(null,1080,1440)
            renderer.shell = shell
            renderer.paths = paths
            val top = paths.layers-1
            val z = paths.height(top)/2
            for ((name, frame) in listOf(
                "model" to LayerFrame(top,false,false,-.35f,1.1f,1f,128f,128f,z),
                "cut" to LayerFrame(top/2,false,true,-.35f,.95f,1f,128f,128f,z),
                "flat" to LayerFrame(top/2,true,false,0f,0f,1.1f,128f,128f,0f))) {
                val times = (0..11).map {
                    renderer.frame = frame.copy(yaw=frame.yaw+it*.01f,layer=frame.layer-it%2)
                    measureNanoTime {
                        renderer.onDrawFrame(null)
                        GLES30.glFinish()
                        check(GLES30.glGetError()==GLES30.GL_NO_ERROR)
                    } / 1_000_000.0
                }
                val pixels = java.nio.ByteBuffer.allocateDirect(1080*1440*4)
                GLES30.glReadPixels(0,0,1080,1440,GLES30.GL_RGBA,GLES30.GL_UNSIGNED_BYTE,pixels)
                val image = android.graphics.Bitmap.createBitmap(1080,1440,android.graphics.Bitmap.Config.ARGB_8888)
                image.copyPixelsFromBuffer(pixels)
                File(cache,"layers-$name.png").outputStream().use {
                    image.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
                report("%s first=%.1f ms median=%.1f ms".format(name,times[0],times.drop(1).sorted()[5]))
            }
        }
    }

    private fun offscreen(draw: () -> Unit) {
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
            draw()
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
