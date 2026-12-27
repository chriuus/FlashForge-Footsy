package org.footsy.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.io.ByteArrayOutputStream
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class PlateTest {
    @get:Rule val cache = TemporaryFolder()
    private val bounds = Bounds(30f,32f,100f,110f,17f)
    private val model = Placement(listOf(Mesh(ByteBuffer.allocate(0),bounds,setOf(3,4),1)),bounds)
    private fun towerAt(x: Float, y: Float) =
        estimateTower(Layout(towerX=listOf(x), towerY=listOf(y)),1,listOf(model))

    @Test fun upwardOrbitIncreasesTiltAndStaysWithinLimits() {
        assertEquals(.95f, orbitTilt(.65f, -100f, 1000), .0001f)
        assertEquals(.35f, orbitTilt(.65f, 100f, 1000), .0001f)
        assertEquals(1.54f, orbitTilt(.65f, -1000f, 1000))
        assertEquals(0f, orbitTilt(.65f, 1000f, 1000))
    }

    @Test fun wallOffsetsUseWidthInheritanceAndFirstLayerCompensation() {
        val l = Layout.read("""{"line_width":"0.42","outer_wall_line_width":"0",
            "inner_wall_line_width":"0","initial_layer_line_width":"0",
            "elefant_foot_compensation":"0.1","wall_loops":"4","layer_height":"0.16"}""")
        assertArrayEquals(floatArrayOf(.31f,.687f,1.064f,1.441f),l.walls!!.insets(l,.1f),.00051f)
        assertArrayEquals(floatArrayOf(.21f,.596f,.981f,1.367f),l.walls.insets(l,2f),.00051f)
    }

    @Test fun wallLimitsAndTerminalLayer() {
        val l = Layout.read("""{"wall_loops":"3","only_one_wall_first_layer":"1",
            "top_one_wall_type":"all top","outer_wall_line_width":"105%"}""")
        assertEquals(.42f,l.walls!!.outer,.00001f)
        assertEquals(1,l.walls.insets(l,.1f,10f)!!.size)
        assertEquals(3,l.walls.insets(l,.3f,10f)!!.size)
        assertEquals(1,l.walls.insets(l,9.9f,10f)!!.size)
        assertNull(Layout.read("""{"wall_loops":"0"}""").walls)
        assertNull(Layout.read("""{"wall_loops":"999"}""").walls)
        assertNull(Layout.read("""{"line_width":"NaN"}""").walls)
    }

    @Test fun sectionCentersFollowSourceLayerHeights() {
        val layout = Layout.read("""{"initial_layer_print_height":"0.2","layer_height":"0.08"}""")
        val heights = SectionPlanes(layout,1.03f)
        assertEquals(11,heights.count)
        assertEquals(.1f,heights.center(0),1e-5f)
        assertEquals(.24f,heights.center(1),1e-5f)
        assertEquals(.96f,heights.center(10),1e-5f)
        val cube = SectionPlanes(Layout(layerHeight=.16f),20f)
        assertEquals(125,cube.count)
        assertEquals(19.96f,cube.center(124),1e-5f)
        assertEquals(100,SectionPlanes(Layout(),20f).count)
        assertThrows(IllegalArgumentException::class.java) { heights.center(12) }
    }

    @Test fun meshCacheKeysAreIndependentOfBufferContents() {
        val data = ByteBuffer.allocateDirect(24)
        val mesh = Mesh(data,bounds,setOf(1),1)
        val cache = hashMapOf(mesh to 7)
        assertNotEquals(mesh,Mesh(data.duplicate(),bounds,setOf(1),1))
        data.putShort(123)
        assertEquals(7,cache[mesh])
    }

    @Test fun towerPreservesOrRelocates() {
        assertEquals(120f,towerAt(120f,10f).bounds.l)
        for (x in listOf(25f, 101f, 300f)) {
            val b = towerAt(x,50f).bounds
            assertTrue(b.onBed() && !b.overlaps(bounds))
            assertNotEquals(x,b.l)
        }
    }

    @Test fun movementCollisionAndBin() {
        val tower = towerAt(120f,50f)
        val plate = Plate(1,listOf(model),tower)
        assertNull(plate.warning())
        tower.move(-80f,0f)
        assertNotNull(plate.warning())
        plate.showTower = false
        assertNull(plate.warning())
        model.move(-500f,500f)
        assertEquals(0f,model.bounds.l)
        assertEquals(256f,model.bounds.t)
        plate.reset()
        assertTrue(plate.showTower)
        assertEquals(bounds,model.bounds)
        assertEquals(tower.initial,tower.bounds)
    }

    private fun block(l: Float, b: Float, color: Int, on: Boolean = true) = Bounds(l,b,l+20,b+20,10f).let {
        Placement(listOf(Mesh(ByteBuffer.allocate(0),it,setOf(color),1)),it,false,null,on) }

    @Test fun groupKeepsItsShapeAndEditsCanBeUndone() {
        val a = block(10f,10f,1); val b = block(60f,40f,2); val c = block(200f,200f,3)
        val plate = Plate(1,listOf(a,b,c),null)
        val start = plate.arrangement()
        fun drag(items: Set<Placement>, x: Float, y: Float) { val from = plate.arrangement(); plate.drag(items,from,x,y); plate.record(from) }
        drag(setOf(a,b),-50f,30f) // The left model reaches the edge, so both stop there.
        assertEquals(listOf(0f,50f,200f),plate.objects.map { it.bounds.l })
        assertEquals(listOf(40f,70f,200f),plate.objects.map { it.bounds.b })
        plate.edit { b.on = false }
        assertEquals(setOf(1,3),plate.colors)
        plate.edit { } // Nothing changed, so there is nothing to undo.
        drag(setOf(c),500f,0f)
        assertEquals(236f,c.bounds.l)
        plate.undo(); plate.undo()
        assertTrue(b.on && plate.canRedo)
        assertEquals(200f,c.bounds.l)
        plate.undo()
        assertEquals(start,plate.arrangement())
        assertFalse(plate.canUndo)
        repeat(3) { plate.redo() }
        assertTrue(!b.on && c.bounds.l == 236f && !plate.canRedo)
        plate.reset()
        assertEquals(start,plate.arrangement())
        plate.undo()
        assertFalse(b.on)
        plate.edit { b.on = true }
        assertFalse(plate.canRedo) // A new edit drops the old future.
    }

    @Test fun modelsThatAreOffDoNotCount() {
        val a = block(10f,10f,1); val off = block(15f,15f,2,false)
        val plate = Plate(1,listOf(a,off),null)
        assertNull(plate.warning())
        assertEquals(setOf(1),plate.colors)
        plate.edit { off.on = true }
        assertNotNull(plate.warning())
        plate.reset()
        assertFalse(off.on)
        plate.edit { a.on = false }
        assertEquals("Everything on this plate is turned off",plate.warning())
        val copy = plate.frozen()
        assertEquals(plate.arrangement(),copy.arrangement())
        plate.undo()
        assertNotEquals(plate.arrangement(),copy.arrangement())
    }

    @Test fun meshDependenciesExcludeUnusedAndVirtual() {
        val project = Project((1..4).map {
            ColorRow(it,"#000000","PLA",if (it==4) Recipe(listOf(2,3),listOf(0.4,0.6),null) else null)
        },true)
        assertEquals(setOf(2,3),Plate(1,listOf(model),null).spools(project))
    }

    @Test fun gradientDirectionAndKnots() {
        val g = Gradient(listOf(0.9,0.1),"0,0.9|0.2,0.8|1,0.1",true)
        assertEquals(0.9,g.weights().first(),1e-6)
        assertEquals(0.8,g.weights()[51],1e-6)
        assertEquals(0.1,g.weights().last(),1e-6)
        assertThrows(IllegalArgumentException::class.java) { g.copy(curve="0,1|0,0").weights() }
    }

    @Test fun transformRespectsOrder() {
        val v = floatArrayOf(1f,2f,3f)
        Transform("0 1 0 -1 0 0 0 0 1 3 4 5").apply(v,0)
        assertArrayEquals(floatArrayOf(1f,5f,8f),v,0f)
    }

    @Test fun unsafeOrCyclicXmlKeepsInspectorOnly() {
        for (xml in listOf("<!DOCTYPE model><model/>",
            "<model><resources><object id='1'><components><component objectid='1'/></components></object></resources><build><item objectid='1'/></build></model>",
            "<model><build><item objectid='1' p:path='/3D/../bad.model'/></build></model>")) {
            val buffer = ByteArrayOutputStream()
            ZipOutputStream(buffer).use { out ->
                out.putNextEntry(ZipEntry("Metadata/project_settings.config"))
                out.write("""{"filament_colour":["#123456"]}""".toByteArray())
                out.closeEntry()
                out.putNextEntry(ZipEntry("3D/3dmodel.model"))
                out.write(xml.toByteArray())
                out.closeEntry()
            }
            val project = ProjectReader.inspect(buffer.toByteArray().inputStream(),cache.root)
            assertTrue(project.previewError && project.plates.isEmpty())
            assertEquals(1,project.physical.size)
            assertTrue(cache.root.listFiles()!!.isEmpty())
        }
    }
}
