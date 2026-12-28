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

    /** A real triangle: a long side of 60 mm and a short one of 20 mm, from 40, 50. */
    private fun wedge(): Placement {
        val data = ByteBuffer.allocateDirect(24).order(java.nio.ByteOrder.nativeOrder())
        for ((x,y) in listOf(40 to 50,100 to 50,40 to 70)) data.putShort((x*64).toShort()).putShort((y*64).toShort()).putShort(0).putShort(1)
        data.flip()
        val box = Bounds(40f,50f,100f,70f,10f)
        return Placement(listOf(Mesh(data,box,setOf(1),1)),box)
    }
    private fun same(l: Float, b: Float, r: Float, t: Float, now: Bounds) =
        assertArrayEquals(floatArrayOf(l,b,r,t),floatArrayOf(now.l,now.b,now.r,now.t),.02f)

    @Test fun turnsAroundTheMiddleAndKnowsTheRealOutline() {
        val a = wedge()
        val plate = Plate(1,listOf(a),null)
        val start = plate.arrangement()
        plate.edit { plate.turn(setOf(a),90f) }
        same(60f,30f,80f,90f,a.bounds)
        // The corner at 40, 50 is now on the right at the bottom.
        assertEquals(80f,a.pose.x(40f,50f),.001f); assertEquals(30f,a.pose.y(40f,50f),.001f)
        plate.edit { plate.turn(setOf(a),-45f) }
        // The outline only has three corners, so its box is smaller than the turned box of the start.
        same(70-40/1.41421f,60-40/1.41421f,70+40/1.41421f,60+20/1.41421f,a.bounds)
        repeat(7) { plate.edit { plate.turn(setOf(a),45f) } }
        assertEquals(0f,a.turn); same(40f,50f,100f,70f,a.bounds)
        repeat(9) { plate.undo() }
        assertEquals(start,plate.arrangement())
        plate.redo()
        assertEquals(90f,a.turn)
        plate.reset()
        assertEquals(start,plate.arrangement())
        assertFalse(a.changed)
    }

    @Test fun resizesUpToTheBedAndStaysOnIt() {
        val a = wedge()
        val plate = Plate(1,listOf(a),null)
        assertFalse(plate.resize(setOf(a),1.5f))
        same(25f,45f,115f,75f,a.bounds)
        assertEquals(15f,a.bounds.height,.001f)
        assertTrue(plate.resize(setOf(a),10f))
        assertTrue(a.bounds.onBed() && a.bounds.r-a.bounds.l > 255.9f)
        plate.resize(setOf(a),.0001f)
        assertEquals(.05f,a.size,.0001f)
        // Several models keep their distance in proportion.
        val b = block(10f,10f,1); val c = block(50f,10f,2)
        val pair = Plate(1,listOf(b,c),null)
        pair.resize(setOf(b,c),2f)
        same(0f,0f,40f,40f,b.bounds); same(80f,0f,120f,40f,c.bounds)
        pair.turn(setOf(b,c),180f)
        same(80f,0f,120f,40f,b.bounds); same(0f,0f,40f,40f,c.bounds)
    }

    @Test fun copiesFindAFreePlaceAndCanBeUndone() {
        val a = block(100f,100f,1); val b = block(130f,100f,2)
        val tower = Placement(emptyList(),Bounds(200f,200f,230f,232f,10f),true)
        val plate = Plate(1,listOf(a,b),tower)
        val start = plate.arrangement()
        fun copy(items: Set<Placement>): Set<Placement>? { var made: Set<Placement>? = null; plate.edit { made = plate.duplicate(items) }; return made }
        val c = copy(setOf(a))!!.single()
        assertTrue(c.original === a && c.on && c.bounds.onBed())
        assertEquals(20f,c.bounds.r-c.bounds.l,.01f)
        assertNull(plate.warning())
        plate.edit { plate.turn(setOf(c),30f) }
        val d = copy(setOf(c))!!.single()
        assertTrue(d.original === a && d.turn == 30f)
        val both = copy(setOf(a,b))!!
        assertEquals(2,both.size)
        assertEquals(6,plate.objects.size)
        assertNull(plate.warning())
        assertEquals(setOf(1,2),plate.colors)
        assertEquals(2,plate.content.size)
        val twin = plate.frozen()
        assertEquals(plate.arrangement(),twin.arrangement())
        assertTrue(twin.objects.all { it.original == null || it.original in twin.objects })
        repeat(4) { plate.undo() }
        assertEquals(start,plate.arrangement()); assertEquals(listOf(a,b),plate.objects)
        plate.redo()
        assertEquals(listOf(a,b,c),plate.objects)
        // Another future: the old copies stay away.
        val e = copy(setOf(b))!!.single()
        assertEquals(listOf(a,b,c,e),plate.objects)
        assertNotEquals(plate.arrangement(),twin.arrangement())
        plate.edit { c.gone = true }
        assertEquals(listOf(a,b,e),plate.objects)
        plate.reset()
        assertEquals(start,plate.arrangement())
        plate.undo()
        assertEquals(listOf(a,b,e),plate.objects)
        // Every copy that fits stands free, and a full plate says no.
        var count = 0
        while (copy(setOf(a)) != null) { count++; assertNull(plate.warning()) }
        assertTrue("$count",count in 40..100)
        assertTrue(plate.objects.all { it.bounds.onBed() })
        val large = Bounds(0f,0f,256f,200f,5f).let { Placement(listOf(Mesh(ByteBuffer.allocate(0),it,setOf(1),1)),it) }
        assertNull(Plate(1,listOf(large),null).duplicate(setOf(large)))
    }

    @Test fun onlyRealOutlinesTouch() {
        // Two wedges whose boxes overlap, with free space between the slopes.
        val a = wedge(); val b = wedge()
        val plate = Plate(1,listOf(a,b),null)
        plate.turn(setOf(b),180f)
        plate.edit { b.dx += 8f; b.dy += 8f }
        assertTrue(a.bounds.overlaps(b.bounds)); assertNull(plate.warning())
        plate.edit { b.dx -= 12f; b.dy -= 12f }
        assertNotNull(plate.warning())
        // Free on paper, but close enough to fuse.
        val c = block(10f,10f,1); val d = block(30.3f,10f,1)
        val pair = Plate(1,listOf(c,d),null)
        assertNull(pair.warning()) // The author's own spacing.
        pair.edit { d.dy += 1f }
        assertNotNull(pair.warning())
        pair.edit { d.dx += 3f }
        assertNull(pair.warning())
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
