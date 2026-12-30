// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

enum class IpFamily {
    V4, V6;

    companion object {
        fun of(address: InetAddress?): IpFamily? = when (address) {
            is Inet6Address -> V6
            is Inet4Address -> V4
            else -> null
        }
    }
}

object RelayAddressFilter {
    /** The addresses of [family] only; none is an unknown host (the network lacks that family). */
    fun only(family: IpFamily, host: String, all: List<InetAddress>): List<InetAddress> =
        all.filter { IpFamily.of(it) == family }.ifEmpty { throw UnknownHostException("$host has no ${family.name} address") }

    /** An address for the logs: its family and first part only, never the whole of it. */
    fun mask(address: InetAddress?): String = when (address) {
        is Inet6Address -> "v6 " + address.hostAddress.orEmpty().substringBefore(':') + ":…"
        is Inet4Address -> "v4 " + address.hostAddress.orEmpty().substringBefore('.') + ".x.x.x"
        else -> "?"
    }
}

/** [base], keeping one address family only. */
class FamilyDns(private val family: IpFamily, private val base: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        RelayAddressFilter.only(family, hostname, base.lookup(hostname))
}

/** Which way a relayed request leaves: OkHttp on one family, or a Chromium network stack. */
enum class RelayRoute { V4, CHROMIUM, V6 }

/**
 * Some free accounts get every relayed command refused (402) while the same account plays in
 * Chrome: Spotify then checks the request's shape down to the network stack. A refused request is
 * sent again over the next route; the one that is answered is kept for the session.
 */
class RelayRoutes(private val chromiumAvailable: () -> Boolean) {
    @Volatile var kept: RelayRoute = RelayRoute.V4
        private set

    /** The next route not in [tried], null when none is left. */
    fun next(tried: Collection<RelayRoute>): RelayRoute? = RelayRoute.entries.firstOrNull {
        it !in tried && (it != RelayRoute.CHROMIUM || chromiumAvailable())
    }

    fun won(route: RelayRoute) { kept = route }
}
