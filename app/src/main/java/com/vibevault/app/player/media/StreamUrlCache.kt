/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.player.media

private const val STREAM_KEY_PREFIX = "vibevault:stream:"
private const val EXPIRY_MARGIN_MS = 30_000L
private val SIZE_PARAM = Regex("[?&]maxBitRate=\\d+")
private val EXPIRE_PARAM = Regex("[?&/]expire[=/](\\d+)")

/** The one key for a track's cached URL and cached bytes. Accepts raw ids, "track/<id>", URLs and existing keys. */
internal fun streamCacheKey(id: String): String {
    val raw = id.removePrefix(STREAM_KEY_PREFIX).trim()
    return STREAM_KEY_PREFIX + if ("://" in raw) raw else raw.substringAfterLast('/')
}

internal fun isPlayableStreamUrl(url: String, nowMillis: Long): Boolean {
    if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) return false
    val expireSeconds = EXPIRE_PARAM.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return true
    return expireSeconds * 1_000L > nowMillis + EXPIRY_MARGIN_MS
}

/** Identifies the audio file behind [url], ignoring host, expiry and signature, so bytes of two files never mix. */
internal fun streamSourceTag(url: String): String {
    val query = url.substringAfter('?', "")
    if ("googlevideo.com" in url.substringBefore('?')) {
        val params = query.split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        return "yt:${params["itag"]}:${params["clen"] ?: params["lmt"]}"
    }
    // A Subsonic server has one address for a song and names the wanted size in the query.
    return url.substringBefore('?').substringAfter("://").substringAfter('/') + SIZE_PARAM.find(url)?.value.orEmpty()
}

internal data class CachedStreamUrl(
    val url: String,
    val requestHeaders: Map<String, String>,
    val clientName: String,
)

internal class StreamUrlCache(
    private val maxEntries: Int = 500,
    private val currentTimeMillis: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(
        val stream: CachedStreamUrl,
        val expiresAtMillis: Long,
    )

    private val entries =
        object : LinkedHashMap<String, Entry>(0, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
                size > maxEntries
        }
    private val generations = HashMap<String, Long>()

    init {
        require(maxEntries > 0) { "maxEntries must be greater than zero" }
    }

    operator fun get(mediaId: String): CachedStreamUrl? =
        synchronized(entries) {
            val key = streamCacheKey(mediaId)
            val entry = entries[key] ?: return@synchronized null
            val now = currentTimeMillis()
            if (entry.expiresAtMillis <= now || !isPlayableStreamUrl(entry.stream.url, now)) {
                entries.remove(key)
                advanceGeneration(key)
                null
            } else {
                entry.stream
            }
        }

    fun clientName(mediaId: String): String? =
        synchronized(entries) { entries[streamCacheKey(mediaId)]?.stream?.clientName }

    fun generation(mediaId: String): Long =
        synchronized(entries) { generations[streamCacheKey(mediaId)] ?: 0L }

    fun put(
        mediaId: String,
        url: String,
        requestHeaders: Map<String, String>,
        clientName: String,
        expiresInSeconds: Int,
        expectedGeneration: Long = generation(mediaId),
    ): Boolean {
        val now = currentTimeMillis()
        if (!isPlayableStreamUrl(url, now)) return false
        val key = streamCacheKey(mediaId)
        val ttlMillis = expiresInSeconds.coerceAtLeast(0).toLong() * 1_000L
        val expiresAtMillis =
            runCatching { Math.addExact(now, ttlMillis) }
                .getOrDefault(Long.MAX_VALUE)

        synchronized(entries) {
            if ((generations[key] ?: 0L) != expectedGeneration) return false
            entries[key] =
                Entry(
                    stream = CachedStreamUrl(url, requestHeaders.toMap(), clientName),
                    expiresAtMillis = expiresAtMillis,
                )
            return true
        }
    }

    fun invalidate(mediaId: String) {
        val key = streamCacheKey(mediaId)
        synchronized(entries) {
            entries.remove(key)
            advanceGeneration(key)
        }
    }

    /** Forgets every URL but [exceptId]'s. */
    fun invalidateAll(exceptId: String?) {
        val except = exceptId?.let(::streamCacheKey)
        synchronized(entries) {
            for (key in entries.keys - except) {
                entries.remove(key)
                advanceGeneration(key.orEmpty())
            }
        }
    }

    fun invalidateByUrl(url: String) {
        synchronized(entries) {
            val matchingKeys = entries.entries
                .filter { it.value.stream.url == url }
                .map { it.key }
            for (key in matchingKeys) {
                entries.remove(key)
                advanceGeneration(key)
            }
        }
    }

    private fun advanceGeneration(key: String) {
        generations[key] = (generations[key] ?: 0L) + 1L
    }
}
