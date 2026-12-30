// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class FingerprintTest {
    @get:Rule val folder = TemporaryFolder()

    /** Real desktop Chrome headers: the grease brand, its version and the order follow the major. */
    @Test fun `brands match what Chrome itself sends`() {
        mapOf(
            116 to "\"Chromium\";v=\"116\", \"Not)A;Brand\";v=\"24\", \"Google Chrome\";v=\"116\"",
            120 to "\"Not_A Brand\";v=\"8\", \"Chromium\";v=\"120\", \"Google Chrome\";v=\"120\"",
            124 to "\"Chromium\";v=\"124\", \"Google Chrome\";v=\"124\", \"Not-A.Brand\";v=\"99\"",
            131 to "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
        ).forEach { (major, header) -> assertEquals(header, Fingerprint(major, 1, 1, "6.8.0").secChUa) }
    }

    @Test fun `the user agent is reduced, the full version stays in the hints`() {
        val f = Fingerprint(141, 7390, 122, "6.8.0")
        assertEquals("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36", f.userAgent)
        assertEquals("141.0.7390.122", f.fullVersion)
    }

    @Test fun `an install keeps its browser across restarts and follows the WebView's updates`() {
        val file = File(folder.root, "spotify/browser.json")
        val first = Fingerprint.load(file, "141.0.7390.122", Random(1))
        assertEquals(Fingerprint(141, 7390, 122, first.kernel), first)
        assertEquals(first, Fingerprint.load(file, "141.0.7390.122", Random(2)))
        assertEquals(first.copy(major = 143, build = 7499, patch = 40), Fingerprint.load(file, "143.0.7499.40", Random(3)))
    }

    @Test fun `a broken file is drawn again, and an unreadable version still gives a plausible Chrome`() {
        val file = folder.newFile().apply { writeText("{broken") }
        val f = Fingerprint.load(file, "not a version", Random(1))
        assertTrue(f.major in 100..300 && f.build > 0 && f.patch > 0 && f.kernel in Fingerprint.KERNELS)
        assertEquals(f, Fingerprint.load(file, null, Random(9)))
        assertNull(Fingerprint.parseEngine("141.0"))
    }

    @Test fun `accept-language is written the way Chromium writes it`() {
        assertEquals("fr-CH,fr;q=0.9,en;q=0.8", Fingerprint.acceptLanguage(listOf("fr-CH", "fr", "en")))
        assertEquals("en", Fingerprint.acceptLanguage(listOf("en")))
        assertFalse(Fingerprint.acceptLanguage(List(12) { "l$it" }).contains(";q=0.0"))
    }
}
