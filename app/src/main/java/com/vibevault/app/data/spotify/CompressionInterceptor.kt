// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import okhttp3.CompressionInterceptor
import okhttp3.CompressionInterceptor.DecompressionAlgorithm
import okhttp3.Gzip
import okhttp3.brotli.Brotli
import okhttp3.zstd.Zstd
import okio.Buffer
import okio.BufferedSource
import okio.InflaterSource
import okio.Source
import java.util.zip.Inflater

/**
 * Chrome's Accept-Encoding, each encoding with its decoder: OkHttp's transparent gzip covers gzip
 * alone, while Spotify answers track-playback in zstd and connect-state in gzip or br.
 */
object SpotifyCompression {
    /** HTTP's `deflate`: zlib-wrapped, as java.util.zip reads it by default. */
    private object Deflate : DecompressionAlgorithm {
        override val encoding = "deflate"
        override fun decompress(compressedSource: BufferedSource): Source = InflaterSource(compressedSource, Inflater())
    }

    /** In Chrome's own order ("gzip, deflate, br, zstd"). */
    val decoders: List<DecompressionAlgorithm> = listOf(Gzip, Deflate, Brotli, Zstd)

    /** A zstd frame of "ok": whether zstd's native decoder loads on this phone. */
    private val ZSTD_PROBE = byteArrayOf(0x28, 0xb5.toByte(), 0x2f, 0xfd.toByte(), 0x04, 0x58, 0x11, 0x00, 0x00, 0x6f, 0x6b, 0xf9.toByte(), 0x5c, 0x14, 0x16)

    private fun zstdLoads(): Boolean = try {
        Buffer().apply { writeAll(Zstd.decompress(Buffer().write(ZSTD_PROBE))) }.readUtf8() == "ok"
    } catch (e: Throwable) { // UnsatisfiedLinkError is an Error
        Logbook.log("zstd decoder unavailable (${e.javaClass.simpleName}): Accept-Encoding without zstd")
        false
    }

    /** Without zstd when its decoder cannot load: a shorter list beats an answer that cannot be read. */
    val interceptor: CompressionInterceptor by lazy {
        val zstd = zstdLoads()
        CompressionInterceptor(*decoders.filter { zstd || it !== Zstd }.toTypedArray())
    }
}
