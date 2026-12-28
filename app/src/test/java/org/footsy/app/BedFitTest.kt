package org.footsy.app

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BedFitTest {
    private fun solid(vararg boxes: FloatArray, color: Int = 1, on: Boolean = true, height: Float = 20f): Placement {
        val data = ByteBuffer.allocateDirect(boxes.size * 48).order(ByteOrder.nativeOrder())
        fun point(x: Float, y: Float) { for (v in listOf((x * 64).toInt(), (y * 64).toInt(), 0, color)) data.putShort(v.toShort()) }
        for ((l, b, r, t) in boxes) { point(l, b); point(r, b); point(r, t); point(l, b); point(r, t); point(l, t) }
        data.flip()
        val bounds = Bounds(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] }, height)
        return Placement(listOf(Mesh(data.slice().order(ByteOrder.nativeOrder()), bounds, setOf(color), 1)), bounds, false, null, on)
    }
    private fun box(l: Int, b: Int, w: Int, d: Int, color: Int = 1, on: Boolean = true, height: Float = 20f) =
        solid(floatArrayOf(l.toFloat(), b.toFloat(), (l + w).toFloat(), (b + d).toFloat()), color = color, on = on, height = height)

    private val large = Layout(350f, 320f)
    private fun fit(vararg plates: List<Placement>, layout: Layout = large) = BedFit.fit(Project((1..2).map { ColorRow(it, "#112233", "PLA", null) },
        false, layout, plates.mapIndexed { i, p -> Plate(i + 1, p, null) }), layout).plates
    private fun gap(a: Bounds, b: Bounds) = maxOf(a.l - b.r, b.l - a.r, a.b - b.t, b.b - a.t)

    @Test fun leavesPlatesAloneThatFit() {
        val a = box(10, 10, 200, 200); val b = box(300, 10, 20, 20)
        val plates = fit(listOf(a), listOf(b))
        assertTrue(a.dx == 0f && a.dy == 0f && plates[0].note == null && plates[0].objects.single() === a)
        assertTrue(b.bounds.onBed() && plates[1].note != null)
        // Only its position on the bed is new, so this is not an edit by the user.
        assertFalse(b.changed)
        b.move(3f, 3f); assertTrue(b.changed)
        plates[1].reset(); assertFalse(b.changed); assertTrue(b.bounds.onBed())
        val copy = plates[1].frozen().objects.single()
        assertEquals(b.bounds, copy.bounds); assertFalse(copy.changed)
    }

    @Test fun keepsTheArrangementWhenItFitsAsAWhole() {
        val a = box(100, 90, 100, 100); val b = box(210, 95, 100, 90)
        val plate = fit(listOf(a, b)).single()
        assertTrue(plate.printing.all { it.bounds.onBed() })
        assertEquals(110f, b.bounds.l - a.bounds.l, .01f)
        assertEquals(5f, b.bounds.b - a.bounds.b, .01f)
        assertEquals(256f, a.bounds.l + b.bounds.r, .01f)
    }

    @Test fun leavesRoomForThePrimeTower() {
        val a = box(100, 90, 95, 190, 1); val b = box(205, 90, 95, 190, 2)
        val plate = fit(listOf(a, b)).single()
        val used = Footprint(plate.printing)
        assertTrue((0..200 step 4).any { y -> (0..204 step 4).any { x -> used.clear(x + .0, y + .0, x + 52.0, y + 56.0) } })
    }

    @Test fun packsAgainAndThenAddsPlates() {
        // Four corners of a 350 mm bed fit on one plate when they move closer.
        val near = listOf(box(5, 5, 110, 110), box(235, 5, 110, 110), box(5, 205, 110, 110), box(235, 205, 110, 110))
        assertEquals(1, fit(near).size)
        for (a in near) for (b in near) if (a !== b) assertTrue(gap(a.bounds, b.bounds) >= 4)
        // Six of them do not. A plate that follows keeps its number.
        val many = (0..5).map { box(5 + it % 3 * 115, 5 + it / 3 * 150, 110, 110) }
        val plates = fit(many, listOf(box(10, 10, 20, 20)))
        assertEquals(listOf(1, 2, 3), plates.map { it.number })
        assertEquals(listOf(1, 2, 1), plates.map { it.from })
        assertEquals(6, plates[0].objects.size + plates[2].objects.size)
        assertTrue(plates[0].note!!, plates[0].note!!.contains("plates 1 and 3") && plates[2].note == plates[0].note)
        assertNull(plates[1].note)
    }

    @Test fun aPartInsideAFrameStaysThere() {
        fun f(vararg v: Int) = FloatArray(4) { v[it].toFloat() }
        val frame = solid(f(100, 60, 340, 80), f(100, 280, 340, 300), f(100, 60, 120, 300), f(320, 60, 340, 300))
        val inner = box(150, 100, 100, 100)
        assertEquals(1, fit(listOf(frame, inner)).size)
        assertEquals(50f, inner.bounds.l - frame.bounds.l, .01f)
        // It is not part of the frame, so without room for both a new place inside is found as well.
        val more = listOf(solid(f(0, 0, 240, 20), f(0, 220, 240, 240), f(0, 0, 20, 240), f(220, 0, 240, 240)), box(250, 0, 90, 90))
        assertEquals(1, fit(more).size)
        assertFalse(more[1].bounds.l < more[0].bounds.l + 20 || more[1].bounds.r > more[0].bounds.r - 20)
    }

    @Test fun stackedModelsStayTogether() {
        val low = box(5, 5, 100, 100); val top = box(30, 30, 20, 20)
        val plates = fit(listOf(low, top, box(120, 5, 200, 200), box(5, 215, 200, 100)))
        assertTrue(plates.any { low in it.objects && top in it.objects })
        assertEquals(25f, top.bounds.l - low.bounds.l, .01f)
    }

    @Test fun aModelLargerThanTheBedIsNamed() {
        val huge = box(10, 10, 300, 100); val small = box(10, 200, 50, 50); val off = box(300, 250, 40, 40, on = false)
        val plates = fit(listOf(huge, small, off))
        assertEquals(listOf(listOf(small, off), listOf(huge)), plates.map { it.objects })
        assertTrue(plates[0].printing.all { it.bounds.onBed() } && off.bounds.onBed() && !off.on)
        assertTrue(plates[0].note!!, plates[0].note!!.contains("don’t fit your bed are on plate 2"))
        assertNotNull(plates[1].warning())
        assertTrue(OffBed(huge).message!!.startsWith("Too large for your printer. A part here is 300 × 100 mm"))
        assertTrue(OffBed(box(0, 0, 300, 40)).message!!.contains("when it is turned"))
        val long = box(0, 0, 300, 40)
        val alone = Plate(1, listOf(long), null)
        alone.turn(setOf(long), BedFit.turnToFit(long)!!)
        alone.center(long)
        assertEquals(256f, long.bounds.l + long.bounds.r, .01f); assertEquals(256f, long.bounds.b + long.bounds.t, .01f)
        assertTrue(long.bounds.onBed() && !BedFit.tooLarge(long))
        assertNull(BedFit.turnToFit(box(0, 0, 300, 200)))
        assertEquals(1, fit(listOf(box(0, 0, 50, 50, height = 300f))).size)
    }

    @Test fun nothingIsLostOrOverlaps() {
        val random = java.util.Random(7)
        repeat(60) { round ->
            val models = List(1 + random.nextInt(14)) {
                val w = 10 + random.nextInt(120); val d = 10 + random.nextInt(120)
                box(random.nextInt(350 - w), random.nextInt(320 - d), w, d, 1 + random.nextInt(2))
            }
            // Overlapping ones move as one, so remember who belongs together.
            val before = models.map { a -> models.filter { it !== a && it.bounds.overlaps(a.bounds) }.toSet() }
            val plates = fit(models)
            assertEquals(models.toSet(), plates.flatMap { it.objects }.toSet())
            assertEquals(models.size, plates.sumOf { it.objects.size })
            for (p in plates) for (a in p.objects) {
                if (plates.size > 1 || a.changed || a.dx != 0f) assertTrue("round $round", a.bounds.onBed() || BedFit.tooLarge(a))
                for (b in p.objects) if (a !== b && b !in before[models.indexOf(a)])
                    assertFalse("round $round", a.bounds.overlaps(b.bounds) && a.bounds.onBed() && b.bounds.onBed() &&
                        before[models.indexOf(a)].isEmpty())
            }
        }
    }
}
