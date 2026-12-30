// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class FamilyDnsTest {
    private val v4 = InetAddress.getByAddress("spclient", byteArrayOf(85.toByte(), 1, 2, 3))
    private val v6 = InetAddress.getByAddress("spclient", ByteArray(16).also { it[0] = 0x2a; it[1] = 0x01 })
    private fun dns(vararg addresses: InetAddress) = object : Dns { override fun lookup(hostname: String) = addresses.toList() }

    @Test fun `pinning keeps one family, and a network without it has no address`() {
        assertEquals(listOf(v4), FamilyDns(IpFamily.V4, dns(v6, v4)).lookup("spclient"))
        assertEquals(listOf(v6), FamilyDns(IpFamily.V6, dns(v6, v4)).lookup("spclient"))
        assertThrows(UnknownHostException::class.java) { FamilyDns(IpFamily.V6, dns(v4)).lookup("spclient") }
    }

    @Test fun `addresses are masked in the logs`() {
        assertEquals("v4 85.x.x.x", RelayAddressFilter.mask(v4))
        assertEquals("v6 2a01:…", RelayAddressFilter.mask(v6))
        assertEquals(IpFamily.V6, IpFamily.of(v6))
    }

    @Test fun `a refusal goes to the Chromium stack once it is there, then to the other family`() {
        var chromium = false
        val routes = RelayRoutes { chromium }
        assertEquals(RelayRoute.V4, routes.kept)
        assertEquals(RelayRoute.V6, routes.next(listOf(RelayRoute.V4)))
        chromium = true
        assertEquals(RelayRoute.CHROMIUM, routes.next(listOf(RelayRoute.V4)))
        assertEquals(RelayRoute.V6, routes.next(listOf(RelayRoute.V4, RelayRoute.CHROMIUM)))
        assertNull(routes.next(RelayRoute.entries))
        routes.won(RelayRoute.CHROMIUM)
        assertEquals(RelayRoute.CHROMIUM, routes.kept)
    }
}
