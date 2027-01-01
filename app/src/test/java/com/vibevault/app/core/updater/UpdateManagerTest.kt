package com.vibevault.app.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class UpdateManagerTest {
    private fun json(tag: String, asset: String = "VibeVault.apk") = """
        {"tag_name":"$tag","published_at":"2026-12-31T10:00:00Z",
         "body":"## Highlights\r\nBetter sound\r\n- **Queue**: now grows from the button\r\n\r\n* Faster start",
         "assets":[{"name":"notes.txt","size":3,"browser_download_url":"https://x/notes.txt"},
                   {"name":"$asset","size":42,"digest":"sha256:abcd","browser_download_url":"https://x/app.apk"}]}
    """

    @Test
    fun `reads version, apk and notes from a GitHub release`() {
        val release = parseRelease(json("v1.2.0"))
        assertEquals("1.2.0", release.versionName)
        assertEquals("https://x/app.apk", release.downloadUrl)
        assertEquals(42L, release.sizeBytes)
        assertEquals("abcd", release.sha256)
        assertEquals(
            listOf(
                ChangelogItem("Highlights", "Better sound"),
                ChangelogItem("Queue", "now grows from the button"),
                ChangelogItem("Faster start"),
            ),
            release.changelog,
        )
    }

    @Test
    fun `refuses a release without a version or an apk`() {
        assertThrows(IOException::class.java) { parseRelease(json("vb36")) }
        assertThrows(IOException::class.java) { parseRelease(json("v1.2.0", asset = "app.zip")) }
    }

    @Test
    fun `compares versions number by number`() {
        assertTrue(isNewerVersion("1.0.1", "1.0.0"))
        assertTrue(isNewerVersion("1.10", "1.9.5"))
        assertFalse(isNewerVersion("1.0", "1.0.0"))
        assertFalse(isNewerVersion("1.0.9", "1.1.0"))
    }

    @Test
    fun `announces only a release that can be installed`() {
        val release = parseRelease(json("v1.2.0"))
        assertEquals(release, UpdateState.Available(release).newRelease)
        assertEquals(release, UpdateState.Failed("Download failed", release).newRelease)
        assertNull(UpdateState.UpToDate(release).newRelease)
        assertNull(UpdateState.Failed("No connection").newRelease)
    }
}
