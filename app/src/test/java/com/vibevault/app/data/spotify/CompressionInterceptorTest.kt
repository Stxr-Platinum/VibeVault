// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream

class CompressionInterceptorTest {
    private val text = "spotify answers in many encodings"

    private fun decode(encoding: String, bytes: ByteArray): String =
        SpotifyCompression.decoders.first { it.encoding == encoding }.decompress(Buffer().write(bytes)).buffer().readUtf8()

    private fun gzip(s: String) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(s.toByteArray()) } }.toByteArray()
    private fun deflate(s: String) = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(s.toByteArray()) } }.toByteArray()

    @Test fun `the encodings are Chrome's, in Chrome's order`() {
        assertEquals("gzip, deflate, br, zstd", SpotifyCompression.decoders.joinToString(", ") { it.encoding })
    }

    @Test fun `gzip, deflate and brotli are read`() {
        assertEquals(text, decode("gzip", gzip(text)))
        assertEquals(text, decode("deflate", deflate(text)))
        // Brotli of "ok", stored uncompressed.
        assertEquals("ok", decode("br", "iwCAb2sD".decodeBase64()!!.toByteArray()))
    }

    @Test fun `only encodings that can be decoded are announced, and the answer is decoded`() {
        var asked = ""
        val client = OkHttpClient.Builder()
            .addInterceptor(SpotifyCompression.interceptor)
            .addInterceptor { chain ->
                asked = chain.request().header("Accept-Encoding").orEmpty()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2).code(200).message("OK")
                    .header("Content-Encoding", "deflate").body(deflate(text).toResponseBody()).build()
            }.build()
        val request = Request.Builder().url("https://spclient.example/").build()
        client.newCall(request).execute().use { assertEquals(text, it.body.string()) }
        // zstd's decoder is native: listed on a phone, left out where it cannot load (this JVM may not).
        assertTrue(asked, asked.replace(" ", "").startsWith("gzip,deflate,br"))
    }
}
