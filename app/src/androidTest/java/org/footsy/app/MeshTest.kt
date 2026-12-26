@file:Suppress("DEPRECATION")
package org.footsy.app

import android.test.InstrumentationTestCase
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// Device tests use the installed SDK's platform runner and never access a printer.
class MeshTest : InstrumentationTestCase() {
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
        for (code in listOf("F","C","44","FC","43","1C","481")) {
            try { decode(code,3,1); fail("Expected rejection") }
            catch (_: IllegalArgumentException) {}
        }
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
