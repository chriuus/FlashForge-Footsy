@file:Suppress("DEPRECATION")
package org.footsy.app

import android.test.InstrumentationTestCase
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Device tests use the installed SDK's platform runner and never access a printer.
class MeshTest : InstrumentationTestCase() {
    /** A closed block with a rough top of [n] by [n] squares. The left half of the top has another color. */
    private fun rough(storage: MeshStorage, n: Int, size: Float, paint: String = "8") = RawMesh(storage).also { mesh ->
        val m = n+1
        for (top in listOf(true,false)) for (y in 0..n) for (x in 0..n)
            mesh.vertex(20+size*x/n,30+size*y/n,if (top) 5+.2f*kotlin.math.sin(x*.7f)*kotlin.math.cos(y*.9f) else 0f)
        fun quad(a: Int, b: Int, c: Int, d: Int, code: String = "") { mesh.face(a,b,c,code); mesh.face(a,c,d,code) }
        for (y in 0 until n) for (x in 0 until n) {
            val i = y*m+x
            quad(i,i+1,i+m+1,i+m,if (x < n/2) paint else "")
            quad(i+m*m+m,i+m*m+m+1,i+m*m+1,i+m*m)
        }
        for (i in 0 until n) {
            quad(i+1,i,i+m*m,i+1+m*m); val j = i+n*m; quad(j,j+1,j+1+m*m,j+m*m)
            val k = i*m; quad(k,k+m,k+m+m*m,k+m*m); val l = k+n; quad(l+m,l,l+m*m,l+m+m*m)
        }
    }

    fun testLargeMeshUsesPageableBuffers() {
        val cache = instrumentation.targetContext.cacheDir
        if (cache.usableSpace < (900L shl 20)) return
        val directory = java.nio.file.Files.createTempDirectory(cache.toPath(),"large-").toFile()
        try {
            val storage = MeshStorage(directory)
            val source = rough(storage,1000,200f)
            val count = 1000*1000*4+1000*8
            assertEquals(count,source.triangles)
            fun build(budget: Int): Mesh {
                val began = android.os.SystemClock.uptimeMillis()
                val mesh = source.build(emptyList(),0f,0f,1,2,budget,false)
                instrumentation.sendStatus(2,android.os.Bundle().apply { putString("stream",
                    "\n$count triangles, room for $budget: ${mesh.data.capacity()/24} with ${mesh.coarse} mm in ${android.os.SystemClock.uptimeMillis()-began} ms") })
                return mesh
            }
            val all = build(count)
            assertEquals(24*count,all.data.capacity())
            assertEquals(0f,all.coarse)
            for (budget in listOf(count-1,1_500_000,100_000,2_000)) {
                val less = build(budget)
                assertTrue(less.data.capacity() in 24*budget/4..24*budget)
                assertTrue(less.coarse > 0)
                assertEquals(count,less.sourceFaces)
                assertEquals(all.bounds,less.bounds)
                assertEquals(setOf(1,2),less.colors)
            }
            assertTrue(directory.listFiles()!!.isEmpty())
        } finally {
            check(directory.deleteRecursively())
        }
    }

    fun testASimplerShapeStaysClosedAndInPlace() {
        // Paint that splits every triangle again, on half of the top.
        val source = rough(MeshStorage(null),60,30f,"480C2")
        val exact = source.build(emptyList(),0f,0f,1,3,100_000)
        assertEquals(source.triangles,exact.data.capacity()/24)
        val mesh = source.build(emptyList(),0f,0f,1,3,4_000)
        val count = mesh.data.capacity()/24
        assertTrue("$count",count in 1_000..4_000)
        assertEquals(exact.colors,mesh.colors)
        val points = (0 until exact.data.capacity()/8).map { exact.data.getLong(it*8) shl 16 }.toSet()
        val edges = HashMap<Pair<Long,Long>,Int>()
        var painted = 0
        for (t in 0 until count) {
            val v = (0..2).map { mesh.data.getLong((t*3+it)*8) }
            if ((v[0] ushr 48).toInt() != 1) painted++
            // Every point is a real one of the file, and no triangle is flat.
            val p = v.map { it shl 16 }
            assertTrue(points.containsAll(p) && p.toSet().size == 3)
            for (i in 0..2) { val a = p[i]; val b = p[(i+1)%3]; edges.merge(minOf(a,b) to maxOf(a,b),1,Int::plus) }
        }
        assertTrue("$painted of $count",painted in count/8..count/2)
        assertTrue(edges.values.all { it%2 == 0 })
        // The outline at any angle is never smaller than the real one.
        val real = Placement(listOf(exact),exact.bounds); val simple = Placement(listOf(mesh),mesh.bounds)
        for (angle in listOf(0f,17f,45f,200f)) {
            val a = real.turned(angle); val b = simple.turned(angle)
            assertTrue(b.l <= a.l+.02f && b.b <= a.b+.02f && b.r >= a.r-.02f && b.t >= a.t-.02f && b.r-b.l < a.r-a.l+4*mesh.coarse)
        }
    }

    private fun ringMesh(hole: Boolean = false, omitSide: Boolean = false): Mesh {
        val source = RawMesh()
        fun shell(start: Int, lo: Float, hi: Float) {
            for (z in listOf(0f,20f)) {
                source.vertex(lo,lo,z); source.vertex(hi,lo,z)
                source.vertex(hi,hi,z); source.vertex(lo,hi,z)
            }
            for (i in 0..3) {
                if (omitSide && i==3) continue
                val a = start+i
                val b = start+(i+1)%4
                source.face(a,b,a+4,"481")
                source.face(a+4,b,b+4,"4")
            }
        }
        shell(0,0f,20f)
        if (hole) shell(8,6f,14f)
        return source.build(emptyList(),0f,0f,1,2,100)
    }

    fun testWallCentersAcrossAllCubeLayers() {
        val topology = ringMesh().topology!!
        val layout = Layout(layerHeight=.16f)
        val plan = WallPlan(4,.42f,.42f,.42f,.1f)
        val grid = SectionPlanes(layout,20f)
        val lines = ByteBuffer.allocateDirect(32*80).order(ByteOrder.nativeOrder())
        val loops = IntArray(1)
        for (i in 0 until grid.count) {
            val z = grid.center(i)
            val offsets = plan.insets(layout,z,20f)!!
            val n = topology.walls(z,offsets,lines,loops)
            assertEquals(4,loops[0])
            assertEquals(16,n)
            for (j in 0 until n) {
                val x = lines.getFloat(j*32)/64
                val dist = minOf(x,20-x)
                assertEquals(offsets[j/4],dist,.0001f)
                assertEquals(if (j<4) -2f else -3f,lines.getFloat(j*32+12))
            }
        }
    }

    fun testWallHoleOpenEdgesAndBounds() {
        val lines = ByteBuffer.allocateDirect(32*80).order(ByteOrder.nativeOrder())
        val loops = IntArray(1)
        val shape = ringMesh(hole=true).topology!!
        val n = shape.walls(10f,floatArrayOf(.25f),lines,loops)
        assertEquals(2,loops[0])
        assertEquals(setOf(.25f,5.75f,14.25f,19.75f),(0 until n).map { lines.getFloat(it*32)/64 }.toSet())
        assertEquals(-2,ringMesh(omitSide=true).topology!!.walls(10f,floatArrayOf(.25f),lines,loops))
        assertEquals(-1,shape.walls(10f,floatArrayOf(.25f),ByteBuffer.allocateDirect(32),loops))
        assertEquals(-1,shape.walls(10f,floatArrayOf(.25f,.15f),lines,loops))
        assertEquals(0,shape.walls(30f,floatArrayOf(.25f),lines,loops))
    }

    fun testOrcaSectionOfCube() {
        val cube = RawMesh()
        for (i in 0..7) cube.vertex((i and 1)*20f, (i shr 1 and 1)*20f,(i shr 2)*20f)
        val faces = listOf(listOf(0,1,5,4),listOf(1,3,7,5),listOf(3,2,6,7),
            listOf(2,0,4,6),listOf(4,5,7,6),listOf(0,2,3,1))
        for ((i,face) in faces.withIndex()) {
            val (a,b,c,d) = face
            val paint = if (i==0) "0C" else ""
            cube.face(a,b,c,paint)
            cube.face(c,d,a,paint)
        }
        val mesh = cube.build(emptyList(),0f,0f,1,3,12)
        val out = ByteBuffer.allocateDirect(8*32).order(ByteOrder.nativeOrder())
        for (z in listOf(.1f,10f,19.9f,20f)) {
            val n = Geometry.section(mesh.data,z,out)
            assertEquals(if (z==20f) 4 else 8,n)
            var perimeter = 0f
            var painted = 0f
            for (i in 0 until n) {
                fun coord(j: Int) = out.getFloat(i*32+j*4)/64f
                val length = kotlin.math.hypot(coord(0)-coord(4),coord(1)-coord(5))
                perimeter += length
                assertEquals(z,coord(2),1e-5f)
                assertEquals(coord(3),coord(7))
                if (out.getFloat(i*32+12)==3f) painted += length
            }
            assertEquals(80f,perimeter,.001f)
            assertEquals(20f,painted,.001f)
        }
        assertEquals(0,Geometry.section(mesh.data,0f,out))
        assertEquals(0,Geometry.section(mesh.data,21f,out))
        assertEquals(-1,Geometry.section(mesh.data,5f,ByteBuffer.allocateDirect(32)))
        assertEquals(-1,Geometry.section(mesh.data,Float.NaN,out))
    }

    private fun decode(code: String, count: Int = 32, limit: Int = 100): Mesh {
        val mesh = RawMesh()
        mesh.vertex(0f,0f,0f)
        mesh.vertex(4f,0f,0f)
        mesh.vertex(0f,4f,0f)
        mesh.face(0,1,2,code)
        return mesh.build(emptyList(),0f,0f,4,count,limit)
    }

    fun testBaseAndExtendedIds() {
        assertEquals(setOf(4),decode("").colors)
        assertEquals(setOf(4),decode("0").colors)
        assertEquals(setOf(18),decode("0FC").colors)
        assertEquals(setOf(32),decode("EFC").colors)
    }

    fun testSplitOrderAndConservation() {
        for ((idx,code) in listOf("481","480C2","480C1C3").withIndex()) {
            val mesh = decode(code)
            val buf = mesh.data
            assertEquals(24*(idx+2),buf.capacity())
            var twiceArea = 0
            for (i in 0..idx+1) {
                val at = i*24
                fun x(j: Int) = buf.getShort(at+j*8).toInt()
                fun y(j: Int) = buf.getShort(at+j*8+2).toInt()
                assertEquals(idx+2-i,buf.getShort(at+6).toInt())
                twiceArea += (x(1)-x(0))*(y(2)-y(0)) - (y(1)-y(0))*(x(2)-x(0))
            }
            assertEquals(256*256,twiceArea)
        }
    }

    fun testBadPaintAndBudget() {
        for (code in listOf("F","C","44","FC","43","1C")) {
            try { decode(code,3); fail("Expected rejection") }
            catch (_: IllegalArgumentException) {}
        }
        // A color that is not in the file, and more triangles than there is room for.
        try { decode("EFC",31); fail("Expected rejection") } catch (_: IllegalArgumentException) {}
        val small = decode("481",3,1)
        assertEquals(24,small.data.capacity())
        assertEquals(decode("481",3).colors,small.colors)
    }

    fun testAssemblyAndPlateOrigins() {
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { out ->
            fun put(name: String, text: String) {
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
            put("Metadata/project_settings.config","""{"filament_colour":["#00CDEF","#101010"]}""")
            put("Metadata/model_settings.config","<config>" + (0..1).joinToString("") {
                "<plate><model_instance><metadata key='object_id' value='2'/><metadata key='instance_id' value='$it'/></model_instance></plate>"
            } + "</config>")
            put("3D/3dmodel.model","""<model xmlns:p="http://schemas.microsoft.com/3dmanufacturing/production/2015/06">
                <resources><object id="2"><components><component objectid="1" p:path="/3D/Objects/part.model"
                transform="1 0 0 0 1 0 0 0 1 2 0 0"/></components></object></resources>
                <build><item objectid="2" transform="1 0 0 0 1 0 0 0 1 10 20 0"/>
                <item objectid="2" transform="1 0 0 0 1 0 0 0 1 317.2 20 0"/></build></model>""")
            put("3D/Objects/part.model","""<model><resources><object id="1"><mesh><vertices>
                <vertex x="0" y="0" z="0"/><vertex x="10" y="0" z="0"/><vertex x="0" y="5" z="1"/>
                </vertices><triangles><triangle v1="0" v2="1" v3="2" paint_color="481"/></triangles>
                </mesh></object></resources></model>""")
        }
        val p = ProjectReader.inspect(archive.toByteArray().inputStream(),instrumentation.targetContext.cacheDir)
        assertEquals(2,p.plates.size)
        for (plate in p.plates) {
            assertEquals(setOf(1,2),plate.colors)
            assertEquals(12f,plate.objects.single().bounds.l,.001f)
        }
    }
}
