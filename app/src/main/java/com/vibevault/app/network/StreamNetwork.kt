package com.vibevault.app.network

import com.music.innertube.YouTube
import com.music.innertube.models.IpVersion
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Modeled after Obsidian-Music's ObsidianDns:
 * - 5-minute positive DNS cache + 15-minute stale fallback on transient netd failures
 * - Per-host single-flight CompletableFuture deduplication (prevents lookup stampedes)
 * - 5-second negative cooldown to avoid hammering offline DNS
 * - IPv4-first ordering (respecting YouTube.ipVersion) to avoid IPv6 blackholes
 * - DNS-over-HTTPS fallback (1.1.1.1 / 8.8.8.8 via IP bootstrap) when system DNS fails or sinkholes
 */
object StreamDns : Dns {
    private const val FRESH_TTL_MS = 5 * 60_000L
    private const val STALE_FALLBACK_TTL_MS = 15 * 60_000L
    private const val NEGATIVE_COOLDOWN_MS = 5_000L
    private const val MAX_CACHE_ENTRIES = 128
    private const val DOH_BUDGET_MS = 4_000L

    private val DOH_BOOTSTRAP_IPS = setOf("1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4")
    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname !in DOH_BOOTSTRAP_IPS) {
                        throw UnknownHostException("Non-bootstrap DoH host rejected: $hostname")
                    }
                    return listOf(InetAddress.getByName(hostname))
                }
            })
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val resolvedAtMs: Long,
    )

    private class NetworkCache {
        val positiveCache = ConcurrentHashMap<String, CacheEntry>()
        val negativeUntil = ConcurrentHashMap<String, Long>()
        val inFlightLookups = ConcurrentHashMap<String, CompletableFuture<List<InetAddress>>>()
    }

    @Volatile
    private var networkCache = NetworkCache()

    fun clearCache() {
        networkCache = NetworkCache()
    }

    fun orderAddresses(
        addresses: List<InetAddress>,
        ipVersion: IpVersion = YouTube.ipVersion,
    ): List<InetAddress> {
        if (addresses.isEmpty()) return addresses
        return when (ipVersion) {
            IpVersion.IPV4 -> addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses }
            IpVersion.IPV6 -> addresses.filterIsInstance<Inet6Address>().ifEmpty { addresses }
            IpVersion.AUTO -> {
                if (addresses.size <= 1) return addresses
                val ipv4 = addresses.filterIsInstance<Inet4Address>()
                val other = addresses.filterNot { it is Inet4Address }
                ipv4 + other
            }
        }
    }

    internal fun isPublicInternetHost(hostname: String): Boolean {
        val clean = hostname.trim().lowercase().trimEnd('.')
        if (clean.isEmpty() || clean == "localhost") return false
        if (!clean.contains('.')) return false
        if (IPV4_LITERAL_REGEX.matches(clean) || clean.contains(':')) return false
        return !clean.endsWith(".local") &&
            !clean.endsWith(".lan") &&
            !clean.endsWith(".home") &&
            !clean.endsWith(".internal") &&
            !clean.endsWith(".arpa")
    }

    internal fun isSinkholeResponse(hostname: String, addresses: List<InetAddress>): Boolean {
        if (!isPublicInternetHost(hostname) || addresses.isEmpty()) return false
        return addresses.all { it.isLoopbackAddress || it.isAnyLocalAddress }
    }

    internal fun parseDohJsonAddresses(hostname: String, jsonBody: String): List<InetAddress> {
        if (jsonBody.isBlank()) return emptyList()
        return try {
            val root = JSONObject(jsonBody)
            val answers = root.optJSONArray("Answer") ?: return emptyList()
            val parsed = ArrayList<InetAddress>(answers.length())
            for (i in 0 until answers.length()) {
                val entry = answers.optJSONObject(i) ?: continue
                val recordType = entry.optInt("type", -1)
                if (recordType != 1 && recordType != 28) continue
                val data = entry.optString("data", "").trim()
                if (data.isEmpty()) continue
                val addr = parseLiteralAddress(hostname, data, recordType) ?: continue
                if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress) continue
                parsed.add(addr)
            }
            parsed.distinctBy { it.hostAddress }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun parseLiteralAddress(hostname: String, literal: String, recordType: Int): InetAddress? {
        return when (recordType) {
            1 -> {
                if (!IPV4_LITERAL_REGEX.matches(literal)) return null
                val parts = literal.split('.')
                if (parts.size != 4) return null
                val bytes = ByteArray(4)
                for (i in 0 until 4) {
                    val v = parts[i].toIntOrNull() ?: return null
                    if (v !in 0..255) return null
                    bytes[i] = v.toByte()
                }
                InetAddress.getByAddress(hostname, bytes)
            }
            28 -> {
                if (!literal.contains(':') || literal.any { c ->
                        c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F' && c != ':' && c != '.'
                    }
                ) {
                    return null
                }
                val raw = InetAddress.getByName(literal).address
                InetAddress.getByAddress(hostname, raw)
            }
            else -> null
        }
    }

    internal fun lookupViaDoh(hostname: String): List<InetAddress> {
        if (!isPublicInternetHost(hostname)) return emptyList()
        val encoded = URLEncoder.encode(hostname, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$encoded&type=A",
            "https://8.8.8.8/resolve?name=$encoded&type=A",
            "https://1.0.0.1/dns-query?name=$encoded&type=A",
            "https://1.1.1.1/dns-query?name=$encoded&type=AAAA",
            "https://8.8.8.8/resolve?name=$encoded&type=AAAA",
        )
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DOH_BUDGET_MS)
        for (url in endpoints) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L || Thread.currentThread().isInterrupted) break
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                val call = dohClient.newCall(req)
                call.timeout().timeout(minOf(remaining, TimeUnit.SECONDS.toNanos(2)), TimeUnit.NANOSECONDS)
                call.execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val body = res.body?.string().orEmpty()
                    val addrs = parseDohJsonAddresses(hostname, body)
                    if (addrs.isNotEmpty()) return addrs
                }
            } catch (_: Throwable) {
                // Try next DoH endpoint
            }
        }
        return emptyList()
    }

    internal fun lookupWithFallback(
        hostname: String,
        nowMs: Long = System.currentTimeMillis(),
        ipVersion: IpVersion = YouTube.ipVersion,
        dohLookup: (String) -> List<InetAddress> = { emptyList() },
        systemLookup: (String) -> List<InetAddress> = { Dns.SYSTEM.lookup(it) },
    ): List<InetAddress> {
        val startedAt = System.nanoTime()
        val cache = networkCache
        val positiveCache = cache.positiveCache
        val negativeUntil = cache.negativeUntil
        val inFlightLookups = cache.inFlightLookups
        val key = "${hostname.lowercase()}:${ipVersion.name}"

        val cached = positiveCache[key]
        if (cached != null && (nowMs - cached.resolvedAtMs) < FRESH_TTL_MS) {
            return cached.addresses
        }
        val negExpiry = negativeUntil[key]
        if (negExpiry != null && nowMs < negExpiry) {
            if (cached != null && (nowMs - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                return cached.addresses
            }
            throw UnknownHostException("DNS temporarily unavailable for $hostname")
        }

        val mine = CompletableFuture<List<InetAddress>>()
        val existing = inFlightLookups.putIfAbsent(key, mine)
        if (existing != null) {
            return try {
                existing.get(DOH_BUDGET_MS + 4_000L, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw UnknownHostException("DNS lookup interrupted for $hostname").apply { initCause(e) }
            } catch (e: TimeoutException) {
                cached?.takeIf { nowMs - it.resolvedAtMs < STALE_FALLBACK_TTL_MS }?.addresses
                    ?: throw UnknownHostException("DNS lookup timed out for $hostname").apply { initCause(e) }
            } catch (e: ExecutionException) {
                if (cached != null && (nowMs - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                    cached.addresses
                } else {
                    throw (e.cause as? UnknownHostException)
                        ?: UnknownHostException("DNS temporarily unavailable for $hostname")
                }
            }
        }

        return try {
            var resolved: List<InetAddress> = emptyList()
            var lastUhe: UnknownHostException? = null
            var sinkholed = false

            try {
                val sysAddrs = systemLookup(hostname)
                if (sysAddrs.isNotEmpty() && !isSinkholeResponse(hostname, sysAddrs)) {
                    resolved = sysAddrs
                } else if (isSinkholeResponse(hostname, sysAddrs)) {
                    sinkholed = true
                }
            } catch (uhe: UnknownHostException) {
                lastUhe = uhe
            }

            if (resolved.isEmpty()) {
                val dohAddrs = runCatching { dohLookup(hostname) }.getOrDefault(emptyList())
                if (dohAddrs.isNotEmpty()) {
                    resolved = dohAddrs
                }
            } else if (ipVersion != IpVersion.IPV6 && resolved.none { it is Inet4Address } && isPublicInternetHost(hostname)) {
                val dohIpv4 = runCatching {
                    dohLookup(hostname).filterIsInstance<Inet4Address>()
                }.getOrDefault(emptyList())
                if (dohIpv4.isNotEmpty()) {
                    resolved = (dohIpv4 + resolved).distinctBy { it.hostAddress }
                }
            }

            val ordered = orderAddresses(resolved, ipVersion)
            if (ordered.isEmpty()) {
                throw lastUhe ?: UnknownHostException(
                    if (sinkholed) "Sinkholed DNS response and DoH fallback failed for $hostname"
                    else "No addresses for $hostname"
                )
            }

            if (positiveCache.size >= MAX_CACHE_ENTRIES && !positiveCache.containsKey(key)) {
                positiveCache.clear()
            }
            positiveCache[key] = CacheEntry(ordered, nowMs + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt))
            negativeUntil.remove(key)
            mine.complete(ordered)
            ordered
        } catch (uhe: UnknownHostException) {
            val finishedAt = nowMs + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
            if (negativeUntil.size >= MAX_CACHE_ENTRIES) negativeUntil.clear()
            negativeUntil[key] = finishedAt + NEGATIVE_COOLDOWN_MS
            if (cached != null && (finishedAt - cached.resolvedAtMs) < STALE_FALLBACK_TTL_MS) {
                mine.complete(cached.addresses)
                return cached.addresses
            }
            mine.completeExceptionally(uhe)
            throw uhe
        } catch (t: Throwable) {
            mine.completeExceptionally(t)
            throw t
        } finally {
            inFlightLookups.remove(key, mine)
        }
    }

    override fun lookup(hostname: String): List<InetAddress> =
        lookupWithFallback(hostname, dohLookup = ::lookupViaDoh)
}

/**
 * Process-wide pooled HTTP client shared across ExoPlayer streaming, stream probing,
 * and YouTube playback resolution to keep TCP/TLS sockets warm.
 */
object StreamNetwork {

    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(StreamDns)
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 12
                }
            )
            .connectionPool(ConnectionPool(16, 2, TimeUnit.MINUTES))
            .proxySelector(object : ProxySelector() {
                override fun select(uri: URI?): List<Proxy> = listOfNotNull(YouTube.proxy ?: Proxy.NO_PROXY)
                override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
            })
            .proxyAuthenticator { _, response ->
                YouTube.proxyAuth?.let { auth ->
                    response.request.newBuilder()
                        .header("Proxy-Authorization", auth)
                        .build()
                } ?: response.request
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    val probeClient: OkHttpClient by lazy {
        sharedClient.newBuilder()
            .connectTimeout(2_500, TimeUnit.MILLISECONDS)
            .readTimeout(2_500, TimeUnit.MILLISECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .build()
    }
}
