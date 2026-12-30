package com.vibevault.app.data.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GqlOpsUpdaterTest {
    private val hash = "a".repeat(64)

    @Test fun `operations are read from a bundle`() {
        val js = """x=new A("fetchLibraryTracks","query","$hash"),y=new A("addToLibrary","mutation","${"b".repeat(64)}"),z=new A("no","query","short")"""
        assertEquals(mapOf("fetchLibraryTracks" to hash, "addToLibrary" to "b".repeat(64)), GqlOpsUpdater.operations(js))
    }

    @Test fun `the page names its build and its bundles`() {
        val html = """<script id="appServerConfig" type="text/plain">{"buildVersion":"web-1"}</script>
            <script src="https://open.spotifycdn.com/cdn/build/web-player/web-player.x1.js"></script>
            <script src="https://evil.example/cdn/build/web-player/web-player.x1.js"></script>"""
        assertEquals("web-1", GqlOpsUpdater.buildVersion(html))
        assertTrue("https://open.spotifycdn.com/cdn/build/web-player/web-player.x1.js" in GqlOpsUpdater.bundleUrls(html))
        assertTrue(GqlOpsUpdater.bundleUrls(html).none { "evil" in it })
        assertNull(GqlOpsUpdater.buildVersion("<html></html>"))
    }
}
