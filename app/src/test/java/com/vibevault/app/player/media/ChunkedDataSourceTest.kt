package com.vibevault.app.player.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class ChunkedDataSourceTest {

    @Test
    fun chunkedModeSplitsReadsIntoBoundedRanges() {
        val payload = ByteArray(100) { (it and 0x7F).toByte() }
        val openedRanges = mutableListOf<Pair<Long, Long>>()
        var pos = 0
        var remainingInRange = 0

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remainingInRange <= 0 || pos >= payload.size) return C.RESULT_END_OF_INPUT
                val n = minOf(length, remainingInRange, payload.size - pos)
                System.arraycopy(payload, pos, buffer, offset, n)
                pos += n
                remainingInRange -= n
                return n
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 32L,
            subRangeOpener = { _, startPos, len ->
                openedRanges += startPos to len
                pos = startPos.toInt()
                remainingInRange = len.toInt()
                len
            },
        )

        val out = ByteArray(100)
        assertEquals(
            100L,
            ds.openResolved(
                startPos = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
                totalClen = 100L,
                hostLabel = "rr1.googlevideo.com",
                sourceUrl = "https://rr1.googlevideo.com/videoplayback?clen=100",
            )
        )

        var totalRead = 0
        while (totalRead < out.size) {
            val n = ds.read(out, totalRead, out.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        assertEquals(100, totalRead)
        assertArrayEquals(payload, out)
        assertEquals(listOf(0L to 32L, 32L to 32L, 64L to 32L, 96L to 4L), openedRanges)
    }

    @Test
    fun reportsHttp403RefusalToCallback() {
        var refusedUrl: String? = null
        var refusedCode: Int? = null

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafeField = unsafeClass.getDeclaredField("theUnsafe")
        unsafeField.isAccessible = true
        val unsafe = unsafeField.get(null)
        val allocateMethod = unsafeClass.getMethod("allocateInstance", Class::class.java)
        val dummySpec = allocateMethod.invoke(unsafe, DataSpec::class.java) as DataSpec

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 64L,
            subRangeOpener = { _, _, _ ->
                throw HttpDataSource.InvalidResponseCodeException(
                    403,
                    "Forbidden",
                    IOException("403"),
                    emptyMap(),
                    dummySpec,
                    ByteArray(0),
                )
            },
            onStreamRefused = { url, code ->
                refusedUrl = url
                refusedCode = code
            },
        )

        assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) {
            ds.openResolved(
                startPos = 0L,
                requestedLength = C.LENGTH_UNSET.toLong(),
                totalClen = 100L,
                hostLabel = "rr1.googlevideo.com",
                sourceUrl = "https://rr1.googlevideo.com/videoplayback?clen=100",
            )
        }
        assertEquals("https://rr1.googlevideo.com/videoplayback?clen=100", refusedUrl)
        assertEquals(403, refusedCode)
    }

    @Test
    fun recoversFromPrematurePassthroughEof() {
        val payload = ByteArray(100) { (it and 0x7F).toByte() }
        var openedTimes = 0
        var pos = 0

        val upstream = object : BaseDataSource(false) {
            override fun open(dataSpec: DataSpec): Long = error("unused")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (openedTimes == 1 && pos >= 40) return C.RESULT_END_OF_INPUT
                if (pos >= payload.size) return C.RESULT_END_OF_INPUT
                val limit = if (openedTimes == 1) minOf(length, 40 - pos) else minOf(length, payload.size - pos)
                System.arraycopy(payload, pos, buffer, offset, limit)
                pos += limit
                return limit
            }

            override fun getUri(): Uri? = null
            override fun close() = Unit
        }

        val ds = ChunkedDataSource(
            upstream = upstream,
            chunkBytes = 1024L,
            subRangeOpener = { _, startPos, _ ->
                openedTimes++
                pos = startPos.toInt()
                (payload.size - pos).toLong()
            },
        )
        val out = ByteArray(100)
        assertEquals(100L, ds.openResolved(0L, C.LENGTH_UNSET.toLong(), totalClen = null, hostLabel = "cdn.example"))

        var totalRead = 0
        while (totalRead < out.size) {
            val n = ds.read(out, totalRead, out.size - totalRead)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        assertEquals(100, totalRead)
        assertEquals(2, openedTimes)
        assertArrayEquals(payload, out)
    }
}
