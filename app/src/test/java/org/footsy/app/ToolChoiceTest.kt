package org.footsy.app

import org.junit.Assert.*
import org.junit.Test

class ToolChoiceTest {
    private fun rows(vararg hex: String) = hex.mapIndexed { i, h -> ColorRow(i + 1, h, "PLA", null) }

    @Test fun suggestsNearestColorsAndKeepsDistinctOnes() {
        val colors = rows("#FFFFFF", "#F4F4F0", "#101010", "#E02020", "#D81818", "#2030D0")
        val choice = ToolChoice.suggest(colors, colors.associate { it.id to 100.0 })
        assertEquals(4, choice.leads.size)
        assertEquals(choice.tools[1], choice.tools[2])
        assertEquals(choice.tools[4], choice.tools[5])
        assertEquals(4, listOf(1, 3, 4, 6).map { choice.tools[it] }.toSet().size)
        assertEquals(2, choice.merged.size)
    }

    @Test fun largerSurfaceKeepsItsOwnColor() {
        val colors = rows("#FFFFFF", "#101010", "#E02020", "#2030D0", "#D81818")
        assertEquals(listOf(3), ToolChoice.suggest(colors, mapOf(1 to 9.0, 2 to 9.0, 3 to 1.0, 4 to 9.0, 5 to 50.0)).merged)
        assertEquals(listOf(5), ToolChoice.suggest(colors, mapOf(1 to 9.0, 2 to 9.0, 3 to 50.0, 4 to 9.0, 5 to 1.0)).merged)
    }

    @Test fun fourOrFewerStaySeparateAndManyStayFast() {
        assertTrue(ToolChoice.suggest(rows("#FFFFFF", "#FFFFFE", "#FFFFFD", "#FFFFFC"), emptyMap()).merged.isEmpty())
        val many = rows(*Array(32) { "#%02X%02X%02X".format(it * 8, 255 - it * 7, it * 37 % 256) })
        val began = System.nanoTime()
        assertEquals(28, ToolChoice.suggest(many, emptyMap()).merged.size)
        assertTrue((System.nanoTime() - began) / 1_000_000 < 3000)
    }

    @Test fun editsKeepEveryToolConsistent() {
        val start = ToolChoice(mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 3), mapOf(1 to 1, 2 to 3, 3 to 4))
        assertEquals(1, start.printed(2))
        assertEquals(2, start.lead(2).printed(1))
        // The lead leaves, so its follower takes over the old tool.
        val left = start.share(1, 2)
        assertEquals(listOf(3, 2, 3, 4), (1..4).map(left::printed))
        // A color can move to an empty tool, and an empty tool disappears.
        assertEquals(2, start.share(2, 4).printed(2))
        assertEquals(setOf(1, 2), start.share(4, 2).leads.keys)
        val swapped = start.swap(1, 2)
        assertEquals(mapOf(1 to 2, 2 to 2, 3 to 1, 4 to 3), swapped.tools)
        assertEquals(1, swapped.printed(2))
        assertEquals(setOf(4, 2, 3), start.swap(1, 4).leads.keys)
        assertThrows(IllegalArgumentException::class.java) { ToolChoice(mapOf(1 to 5), mapOf(5 to 1)) }
        assertThrows(IllegalArgumentException::class.java) { ToolChoice(mapOf(1 to 1, 2 to 2), mapOf(1 to 1)) }
    }

    @Test fun mixesFollowTheirPrintedColors() {
        val rows = rows("#FF0000", "#FE0000", "#0000FF")
        val choice = ToolChoice(mapOf(1 to 1, 2 to 1, 3 to 2), mapOf(1 to 1, 2 to 3))
        fun mix(ids: List<Int>, ratios: List<Double>) = ColorRow(4, "#123456", "PLA", Recipe(ids, ratios, null))
        val plain = choice.apply(mix(listOf(1, 2), listOf(.5, .5)), rows)
        assertNull(plain.recipe)
        assertEquals("#FF0000", plain.hex)
        val mixed = choice.apply(mix(listOf(1, 2, 3), listOf(.25, .25, .5)), rows)
        assertEquals(Recipe(listOf(1, 3), listOf(.5, .5), null), mixed.recipe)
        assertEquals("#800080", mixed.hex)
        val same = mix(listOf(1, 3), listOf(.5, .5))
        assertSame(same, choice.apply(same, rows))
    }
}
