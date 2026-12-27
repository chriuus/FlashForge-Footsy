package org.footsy.app

import org.junit.Assert.*
import org.junit.Test

class SliceReportTest {
    private fun json(layers: Int = 12, seconds: String = "5460.0") = """{"layers":$layers,"tool_commands":3,"tools":[0,2],
        "heat_commands":4,"seconds":$seconds,"filaments":[{"row":1,"grams":2.5,"tower":0.5,"support":0},
        {"row":3,"grams":1.5,"tower":0,"support":0.2}],"first_model_row":3,"outside":false,"collision":true,
        "warnings":[" Check this ","Check this",""]}"""

    @Test fun readsMeasuredResult() {
        val r = SliceReport.parse(json())
        assertEquals("1 h 31 min", r.time)
        assertEquals(4.0, r.grams, 1e-9)
        assertEquals(listOf(1, 3), r.uses.map { it.row })
        assertEquals(setOf(0, 2), r.tools)
        assertEquals(3, r.firstRow)
        assertEquals(listOf("Check this"), r.warnings)
        assertTrue(r.collision)
    }

    @Test fun rejectsEmptyOrBrokenResults() {
        assertThrows(IllegalArgumentException::class.java) { SliceReport.parse(json(layers = 0)) }
        assertThrows(IllegalArgumentException::class.java) { SliceReport.parse(json(seconds = "-1")) }
        assertThrows(RuntimeException::class.java) { SliceReport.parse("{}") }
    }
}
