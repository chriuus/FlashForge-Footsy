package org.footsy.app

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MoreSheetsTest {
    @Test fun onlyAPrivateConnectionCountsAsTailscale() {
        fun at(link: String, vararg n: Int) = MoreSheets.tailnet(link, ByteArray(n.size) { n[it].toByte() })
        assertTrue(at("tun1", 100, 64, 0, 1))
        assertTrue(at("tun0", 100, 127, 255, 254))
        assertFalse("A mobile network can use this range too", at("rmnet_data0", 100, 100, 1, 1))
        assertFalse("Another VPN", at("tun0", 10, 8, 0, 2))
        assertFalse(at("tun0", 100, 63, 0, 1))
        assertFalse(at("tun0", 100, 128, 0, 1))
    }

    @Test fun everyProjectHasItsLicense() {
        val data = JsonParser.parseString(File("src/main/assets/licenses.json").readText()).asJsonObject
        val texts = data.getAsJsonArray("parts").associate { it.asJsonObject["name"].asString to MoreSheets.license(data, it.asJsonObject) }
        assertTrue(texts.values.all { it.length > 200 })
        for (name in listOf("Footsy", "OrcaSlicer", "OrcaStudio Android", "FF-3MF-Converter")) assertTrue(name, "GNU AFFERO GENERAL PUBLIC LICENSE" in texts.getValue(name))
        assertTrue("Justin Hayes" in texts.getValue("FilamentMixer"))
        for (name in listOf("Gson", "Kotlin", "Clipper2", "Boost", "GMP", "CGAL", "OpenSSL", "LLVM C++ library")) assertTrue(name, name in texts)
    }
}
