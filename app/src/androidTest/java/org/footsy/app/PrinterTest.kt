@file:Suppress("DEPRECATION")
package org.footsy.app

import android.os.Bundle
import android.test.InstrumentationTestCase
import java.io.File

/** Reads a real printer only when its address is staged as cache/printer.txt. Never sends anything but status requests. */
class PrinterTest : InstrumentationTestCase() {
    fun testStagedPrinter() {
        val staged = File(instrumentation.targetContext.cacheDir, "printer.txt")
        if (!staged.exists()) return
        val spools = PrinterLink(staged.readText()).spools()
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nspools=$spools\n") })
        assertTrue(spools.keys.all { it in 1..4 })
    }
}
