package org.footsy.app

import org.junit.Assert.*
import org.junit.Test

class ShopTest {
    @Test fun knowsWhereALinkBelongs() {
        for (url in listOf("https://makerworld.com/en/models/1", "https://WWW.makerworld.com/", "https://bambulab.com/en-us/sign-in?to=x", "https://e.bambulab.com/a", "about:blank"))
            assertEquals(url, Shop.Stay, Shop.go(url))
        for (url in listOf("https://example.com/", "https://makerworld.com.example.com/", "https://evilmakerworld.com/", "https://example.com/?u=https://makerworld.com/"))
            assertEquals(url, Shop.Outside, Shop.go(url))
        // The part before @ is not the site.
        assertNotEquals(Shop.Stay, Shop.go("https://makerworld.com@example.com/"))
        assertEquals(Shop.SignIn, Shop.go("https://accounts.google.com/o/oauth2/auth"))
        assertEquals(Shop.SignIn, Shop.go("https://www.facebook.com/dialog/oauth"))
        for (url in listOf("bambulab://bbl/design/model/detail?design_id=1", "intent://x#Intent;end", "https://makerworld.com/en/open-app?toPath=%2Fhome", "https://makerworld.com/open-app", "https://makerworld.com/zh-hans/open-app/"))
            assertEquals(url, Shop.App, Shop.go(url))
        assertEquals(Shop.Stay, Shop.go("https://makerworld.com/en/models/1-open-app"))
        for (url in listOf("file:///data/x", "content://x/y", "javascript:alert(1)", "blob:https://makerworld.com/1", "http://example.com/", "nothing", ""))
            assertEquals(url, Shop.Nowhere, Shop.go(url))
    }

    @Test fun findsTheFileBehindALink() {
        val file = "https://makerworld.bblmw.com/a/b.3mf?at=1&exp=2&key=a%2Bb"
        assertEquals(Shop.File(file, null), Shop.go(file))
        val sealed = java.net.URLEncoder.encode("$file&name=Mini_clip.3mf", "UTF-8")
        for (start in listOf("bambustudio://open?file=", "bambustudioopen://", "bambusuite://open?file="))
            assertEquals(start, Shop.File(file, "Mini_clip.3mf"), Shop.go(start + sealed))
        assertEquals(Shop.File("https://x.org/b.3mf", "Frog.3mf"), Shop.go("orcaslicer://open?file=https%3A%2F%2Fx.org%2Fb.3mf&name=Frog.3mf"))
        assertEquals(Shop.App, Shop.go("bambustudio://open?file=http%3A%2F%2Fx.org%2Fb.3mf"))
        assertEquals(Shop.App, Shop.go("bambustudio://open?file=file%3A%2F%2F%2Fdata%2Fb.3mf"))
        assertEquals(Shop.App, Shop.go("bambustudio://open"))
        // Shapes are caught as well, so that Footsy can say why they don't help.
        assertTrue(Shop.go("https://makerworld.bblmw.com/a/all.zip?key=1") is Shop.File)
        assertTrue(Shop.shapeOnly(null, "https://makerworld.bblmw.com/a/all.zip?key=1.3mf"))
        assertTrue(Shop.shapeOnly("Clip.STL", "https://x.org/1"))
        assertFalse(Shop.shapeOnly("Clip.3mf", "https://x.org/1.zip"))
        assertFalse(Shop.shapeOnly(null, "https://x.org/download"))
    }

    @Test fun namesADownload() {
        assertEquals("Frog & Co.3mf", Shop.named("attachment; filename=\"Frog & Co.3mf\""))
        assertEquals("Größe+1.3mf", Shop.named("attachment; filename=\"x.3mf\"; filename*=UTF-8''Gr%C3%B6%C3%9Fe+1.3mf"))
        assertEquals("My frog.3mf", Shop.named("attachment;filename=My%20frog.3mf"))
        assertNull(Shop.named("inline"))
        assertNull(Shop.named(null))
        val page = "Mini Bag Clip - Free 3D Print Model - MakerWorld"
        assertEquals("Mini clip", Shop.title("Mini_clip.3mf", "https://x.org/1", page))
        for (code in listOf("1101226.3mf", "a70e6a6d1d3df840.3mf", "f3mf")) assertEquals("Mini Bag Clip", Shop.title(code, "https://x.org/1", page))
        assertEquals("Mini Bag Clip", Shop.title(null, "https://x.org/a/0f8c2f1e-22aa.3mf?key=1", page))
        assertEquals("Frog 2", Shop.title(null, "https://x.org/a/Frog%202.3mf?key=1", page))
        assertEquals("1101226", Shop.title("1101226.3mf", "https://x.org/1", "MakerWorld"))
        assertEquals("1101226", Shop.title("1101226.3mf", "https://x.org/1", null))
    }
}
