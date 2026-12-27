package org.footsy.app

import org.junit.Assert.*
import org.junit.Test

class ToolChoiceTest {
    @Test fun manyColorsFollowTheLoadedSpools() {
        val colors = rows("#212121", "#FFEB3B", "#00BCD4", "#4CAF50", "#F4703F")
        val option = CreatorExport.Option(null, colors, "", choice = ToolChoice.suggest(colors, emptyMap(), .2, emptySet()))
        val ideal = option.choice
        val here = mapOf(1 to "#212121", 2 to "#FFEB3B", 3 to "#00BCD4", 4 to "#E91E63")
        option.arrange(here)
        assertTrue(option.onPrinter)
        assertEquals(here, option.choice!!.spools)
        assertEquals(option.suggested, option.choice)
        // Three spools or no printer: back to the best set for the model.
        option.arrange(here - 4)
        assertFalse(option.onPrinter)
        option.arrange(emptyMap())
        assertEquals(ideal!!.spools.values.toSet(), option.choice!!.spools.values.toSet())
        // Up to four colors keep their own colors, on the tools that have them.
        val few = CreatorExport.Option(null, colors.take(2), "", choice = ToolChoice.direct(colors.take(2)))
        few.arrange(here.mapKeys { 5 - it.key })
        assertEquals(mapOf(4 to "#212121", 3 to "#FFEB3B"), few.choice!!.spools)
    }

    private fun rows(vararg hex: String) = hex.mapIndexed { i, h -> ColorRow(i + 1, h, "PLA", null) }
    private fun areas(vararg size: Double) = size.withIndex().associate { (i, s) -> i + 1 to Area(s) }
    private fun merge(colors: List<ColorRow>, areas: Map<Int, Area>) = ToolChoice.suggest(colors, areas, .2, mix = false)

    /** Values printed by the original header, compiled from the same OrcaSlicer source. */
    @Test fun mixerMatchesOrca() {
        for (line in listOf("#6C4E74 #921325 1 #763D68", "#222E31 #A1CD13 2 #376229", "#BE12ED #426966 3 #8242A8",
            "#CE24FC #23D7DA 4 #5E91E5", "#8D2097 #616A06 5 #6D6511", "#956EC2 #8AD403 1 #958C8D", "#136828 #D4571E 2 #496524",
            "#3C5DEE #6E5EC0 3 #545BD7", "#4A9111 #5F5D3B 4 #5A7027", "#513EC2 #53A416 5 #539D20", "#AD6EE5 #389411 1 #A385AD",
            "#D0289A #A34CF5 2 #C22DB6")) {
            val (a, b, sixths, want) = line.split(' ')
            assertArrayEquals(line, Mixer.channels(want), Mixer.lerp(Mixer.channels(a), Mixer.channels(b), sixths.toInt() / 6f))
        }
        assertEquals(Mixer.mix(listOf("#FF0000" to 1, "#FFFF00" to 2)), Mixer.mix(listOf("#FFFF00" to 2, "#FF0000" to 1)))
        assertEquals("#123456", Mixer.mix(listOf("#123456" to 1, "#123456" to 3)))
    }

    @Test fun combinesNearestColorsAndKeepsDistinctOnes() {
        val colors = rows("#FFFFFF", "#F4F4F0", "#101010", "#E02020", "#D81818", "#2030D0")
        for (choice in listOf(merge(colors, areas(9.0, 9.0, 9.0, 9.0, 9.0, 9.0)), ToolChoice.suggest(colors, emptyMap(), .2))) {
            assertEquals(4, choice.used.size)
            assertTrue(choice.mixed.isEmpty())
            assertEquals(choice.blends[1], choice.blends[2])
            assertEquals(choice.blends[4], choice.blends[5])
            assertEquals(2, choice.changed(colors).size)
        }
    }

    @Test fun largerSurfaceKeepsItsOwnColor() {
        val colors = rows("#FFFFFF", "#101010", "#E02020", "#2030D0", "#D81818")
        assertEquals(setOf(3), merge(colors, areas(9.0, 9.0, 1.0, 9.0, 50.0)).changed(colors))
        assertEquals(setOf(5), merge(colors, areas(9.0, 9.0, 50.0, 9.0, 1.0)).changed(colors))
    }

    @Test fun recreatesColorsFromTheOthers() {
        val colors = rows("#3A3A3A", "#FFFF00", "#FFFFFF", "#6A00D5", "#FF0000", "#00FF06", "#FF8000", "#0000FF")
        val choice = ToolChoice.suggest(colors, areas(50.0, 9.0, 9.0, 9.0, 9.0, 9.0, 9.0, 9.0), .3)
        assertTrue(choice.mixed.isNotEmpty())
        // Shares from a real painted model that is mostly dark gray. A little white must not cost it red and yellow.
        val painted = ToolChoice.suggest(colors, areas(72.3, 4.3, .6, 4.8, 6.0, 1.3, 3.4, 1.2), .3)
        // Purple can be mixed from red and blue, but blue cannot be mixed from red and purple.
        assertEquals(setOf("#3A3A3A", "#FFFF00", "#0000FF", "#FF0000"), painted.spools.values.toSet())
        assertEquals(listOf(3, 4, 6, 7), painted.mixed)
        for (pool in listOf(null, colors.map { it.hex } + ToolChoice.BASICS.map { it.second })) for (height in listOf(.08, .2, .3)) {
            val any = ToolChoice.suggest(colors, areas(72.3, 4.3, .6, 4.8, 6.0, 1.3, 3.4, 1.2), height, pool = pool)
            println("MASK $height ${pool != null} ${any.spools.values} ${any.blends.values.map(any::look)}")
            // All eight stay different from each other.
            val looks = any.blends.values.map { Mixer.lab(any.look(it)) }
            for (a in looks.indices) for (b in 0 until a) assertTrue(Mixer.gap(looks[a], looks[b], 1.0) > .004)
        }
        fun error(c: ToolChoice) = colors.sumOf { row ->
            val a = Mixer.lab(row.hex); val b = Mixer.lab(c.look(c.blends.getValue(row.id)))
            (0..2).sumOf { (a[it] - b[it]) * (a[it] - b[it]) } }
        assertTrue(error(choice) < error(merge(colors, emptyMap())) * .7)
        // Orange is mostly yellow with some red, whichever tools they are on.
        val spools = mapOf(1 to "#FF0000", 3 to "#FFFF00")
        assertEquals(Blend(mapOf(3 to 2, 1 to 1)), ToolChoice.ranked("#FF8000", spools, null, .3).first())
        // Gray stays neutral. White without a white spool becomes the grayest mix, not yellow.
        val basics = mapOf(1 to "#0086D6", 2 to "#EC008C", 3 to "#F4EE2A", 4 to "#1A1A1A")
        for (black in listOf("#1A1A1A", "#080A0D", "#000000")) for (height in listOf(.08, .3))
            assertEquals(4, ToolChoice.ranked("#3A3A3A", basics + (4 to black), null, height).first().tool)
        assertNotEquals(3, ToolChoice.ranked("#FFFFFF", basics, null, .3).first().tool)
        assertTrue(ToolChoice.near("#C12E1F", "#E02020") && ToolChoice.near("#212121", "#3A3A3A"))
        assertFalse(ToolChoice.near("#F4703F", "#E91E63") || ToolChoice.near("#E02020", "#E91E63") || ToolChoice.near("#00BCD4", "#0086D6"))
        // A flat top would show plain layers, so mixing is not suggested there.
        assertNotNull(ToolChoice.ranked("#FF8000", spools, Area(9.0, 1.0), .3).first().tool)
    }

    /** Files list the same colors in any order. The tools must follow the printer, not the file. */
    @Test fun colorsFollowTheSpoolsOnThePrinter() {
        val printer = mapOf(1 to "#1A1A1A", 2 to "#F4EE2A", 3 to "#FFFFFF", 4 to "#C12E1F")
        val hex = listOf("#FFFFFF", "#D02A20", "#000000", "#FFF000")
        fun orders(left: List<String>): List<List<String>> = if (left.isEmpty()) listOf(emptyList()) else
            left.flatMap { first -> orders(left - first).map { listOf(first) + it } }
        for (order in orders(hex)) {
            val rows = rows(*order.toTypedArray())
            val choice = ToolChoice.suggest(rows, emptyMap(), .2).arrange(printer)
            assertEquals(mapOf(1 to "#000000", 2 to "#FFF000", 3 to "#FFFFFF", 4 to "#D02A20"), choice.spools)
            // Every color still prints as itself.
            assertTrue(choice.changed(rows).isEmpty())
        }
        // Mixes move with their spools, and a color the printer lacks takes a free tool.
        val mixed = ToolChoice(mapOf(1 to "#FF0000", 2 to "#FFFF00", 3 to "#0086D6"),
            mapOf(1 to Blend(mapOf(1 to 1, 2 to 2)), 2 to Blend.of(3)))
        val moved = mixed.arrange(printer - 1)
        assertEquals("#FFFF00", moved.spools[2])
        assertEquals("#0086D6", moved.spools[1])
        assertEquals(2, moved.blends.getValue(1).parts[2])
        assertEquals(mixed.look(mixed.blends.getValue(1)), moved.look(moved.blends.getValue(1)))
        assertEquals(mixed, mixed.arrange(emptyMap()))
    }

    @Test fun bestSetCanUseSpoolsTheModelLacks() {
        val colors = rows("#00A0A0", "#209050", "#4060C0", "#A040A0", "#E05060", "#E09030", "#90B030")
        val own = ToolChoice.suggest(colors, emptyMap(), .08)
        val any = ToolChoice.suggest(colors, emptyMap(), .08, pool = colors.map { it.hex } + ToolChoice.BASICS.map { it.second })
        fun error(c: ToolChoice) = colors.sumOf { Mixer.gap(Mixer.lab(it.hex), Mixer.lab(c.look(c.blends.getValue(it.id)))) }
        assertTrue("${error(any)} ${error(own)}", error(any) <= error(own) * 1.05)
        assertEquals(4, any.spools.size)
        val few = rows("#FF8000", "#00FF00")
        assertEquals(2, ToolChoice.suggest(few, emptyMap(), .2, pool = listOf("#FF0000", "#FFFF00", "#0086D6")).mixed.size)
    }

    @Test fun patternsStayShortOnThickLayers() {
        assertEquals(3, ToolChoice.patterns(listOf(1, 2), .4).size)
        for (height in listOf(.08, .2, .28, .3)) for (b in ToolChoice.patterns(listOf(1, 2, 4), height))
            assertTrue(b.tool == null && b.cycle in 2..5 && b.cycle * height <= 1.21)
        assertEquals(ToolChoice.patterns(listOf(1, 2, 3, 4), .2).toSet().size, ToolChoice.patterns(listOf(1, 2, 3, 4), .2).size)
    }

    @Test fun fourOrFewerStaySeparateAndManyStayFast() {
        assertTrue(ToolChoice.suggest(rows("#FFFFFF", "#FFFFFE", "#FFFFFD", "#FFFFFC"), emptyMap(), .2).changed(
            rows("#FFFFFF", "#FFFFFE", "#FFFFFD", "#FFFFFC")).isEmpty())
        val many = rows(*Array(32) { "#%02X%02X%02X".format(it * 8, 255 - it * 7, it * 37 % 256) })
        val began = System.nanoTime()
        assertTrue(ToolChoice.suggest(many, emptyMap(), .2, setOf(1, 2, 3)).let { it.used.size <= 4 && it.mixed.none { id -> id <= 3 } })
        val ms = (System.nanoTime() - began) / 1_000_000
        println("32 colors in $ms ms")
        assertTrue("$ms ms", ms < 3000)
    }

    @Test fun editsKeepSpoolsAndColorsConsistent() {
        val start = ToolChoice(mapOf(1 to "#FF0000", 2 to "#FFFF00", 3 to "#0000FF"),
            mapOf(1 to Blend.of(1), 2 to Blend(mapOf(1 to 1, 2 to 2)), 3 to Blend.of(2)))
        assertEquals(setOf(1, 2), start.used)
        assertEquals(listOf(2), start.mixed)
        val swapped = start.swap(1, 4)
        assertEquals("#FF0000", swapped.spools[4])
        assertEquals(Blend(mapOf(4 to 1, 2 to 2)), swapped.blends[2])
        assertEquals(start.look(start.blends.getValue(2)), swapped.look(swapped.blends.getValue(2)))
        assertEquals(setOf(2, 3), start.print(1, Blend.of(3)).print(2, Blend.of(3)).used)
        assertThrows(IllegalArgumentException::class.java) { start.print(1, Blend.of(4)) }
        assertThrows(IllegalArgumentException::class.java) { ToolChoice(mapOf(5 to "#FF0000"), mapOf(1 to Blend.of(1))) }
        assertThrows(IllegalArgumentException::class.java) { ToolChoice(mapOf(1 to "red"), mapOf(1 to Blend.of(1))) }
        assertThrows(IllegalArgumentException::class.java) { Blend(emptyMap()) }
    }

    @Test fun authorMixesFollowThePrintedColors() {
        val rows = rows("#FF0000", "#FE0000", "#0000FF")
        val choice = ToolChoice(mapOf(1 to "#FF0000", 2 to "#0000FF"), mapOf(1 to Blend.of(1), 2 to Blend.of(1), 3 to Blend.of(2)))
        fun mix(ids: List<Int>, ratios: List<Double>, g: Gradient? = null) = ColorRow(4, "#123456", "PLA", Recipe(ids, ratios, g))
        val plain = choice.printed(mix(listOf(1, 2), listOf(.5, .5)), rows)
        assertEquals(setOf(1), plain.parts.keys)
        assertEquals("#FF0000", plain.hex)
        assertEquals(mapOf(1 to .5, 2 to .5), choice.printed(mix(listOf(1, 2, 3), listOf(.25, .25, .5)), rows).parts)
        // An unchanged author mix keeps the author's color on screen.
        assertEquals("#123456", choice.printed(mix(listOf(1, 3), listOf(.5, .5)), rows).hex)
        val mixed = choice.print(3, Blend(mapOf(1 to 1, 2 to 1)))
        assertThrows(IllegalArgumentException::class.java) {
            mixed.printed(mix(listOf(1, 3), listOf(.5, .5), Gradient(listOf(.9, .1), "", false)), rows) }
    }
}
