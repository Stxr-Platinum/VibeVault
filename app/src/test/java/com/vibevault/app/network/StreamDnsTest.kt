package com.vibevault.app.network

import com.music.innertube.models.IpVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class StreamDnsTest {

    @Before
    fun setUp() {
        StreamDns.clearCache()
    }

    @Test
    fun cachesPositiveResultsOrdersIpv4FirstAndServesStaleOnTransientOutage() {
        val v4 = InetAddress.getByAddress("music.youtube.com", byteArrayOf(142.toByte(), 250.toByte(), 182.toByte(), 14))
        val v6 = InetAddress.getByAddress(
            "music.youtube.com",
            byteArrayOf(0x24, 0x04, 0x68, 0x00, 0x40, 0x07, 0x08, 0x0a, 0, 0, 0, 0, 0, 0, 0x20, 0x0e),
        )

        var lookups = 0
        val t0 = 10_000_000L
        val first = StreamDns.lookupWithFallback(
            hostname = "music.youtube.com",
            nowMs = t0,
            ipVersion = IpVersion.AUTO,
            systemLookup = {
                lookups++
                listOf(v6, v4)
            },
        )
        assertEquals(listOf(v4, v6), first)
        assertEquals(1, lookups)

        val cached = StreamDns.lookupWithFallback(
            hostname = "music.youtube.com",
            nowMs = t0 + 60_000L,
            ipVersion = IpVersion.AUTO,
            systemLookup = {
                lookups++
                listOf(v4)
            },
        )
        assertEquals(listOf(v4, v6), cached)
        assertEquals(1, lookups)

        val stale = StreamDns.lookupWithFallback(
            hostname = "music.youtube.com",
            nowMs = t0 + 6 * 60_000L,
            ipVersion = IpVersion.AUTO,
            systemLookup = {
                lookups++
                throw UnknownHostException("netd busy")
            },
        )
        assertEquals(listOf(v4, v6), stale)
        assertEquals(2, lookups)
    }

    @Test
    fun throttlesNegativeLookupsAndFallsBackToDoh() {
        val t0 = 20_000_000L
        var offlineLookups = 0
        assertThrows(UnknownHostException::class.java) {
            StreamDns.lookupWithFallback("offline.example.com", nowMs = t0, ipVersion = IpVersion.AUTO) {
                offlineLookups++
                throw UnknownHostException("offline")
            }
        }
        assertThrows(UnknownHostException::class.java) {
            StreamDns.lookupWithFallback("offline.example.com", nowMs = t0 + 500L, ipVersion = IpVersion.AUTO) {
                offlineLookups++
                throw UnknownHostException("offline")
            }
        }
        assertEquals(1, offlineLookups)

        val dohV4 = InetAddress.getByAddress("blocked.music.youtube.com", byteArrayOf(142.toByte(), 250.toByte(), 72.toByte(), 14))
        var dohCalls = 0
        val resolved = StreamDns.lookupWithFallback(
            hostname = "blocked.music.youtube.com",
            nowMs = t0,
            ipVersion = IpVersion.AUTO,
            dohLookup = {
                dohCalls++
                listOf(dohV4)
            },
            systemLookup = { throw UnknownHostException("NXDOMAIN") },
        )
        assertEquals(listOf(dohV4), resolved)
        assertEquals(1, dohCalls)
    }
}
