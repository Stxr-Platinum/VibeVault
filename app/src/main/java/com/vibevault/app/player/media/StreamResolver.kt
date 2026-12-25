package com.vibevault.app.player.media

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.vibevault.app.constants.AudioQuality
import com.vibevault.app.constants.AudioQualityKey
import com.vibevault.app.data.youtube.YTPlayerUtils
import com.vibevault.app.extensions.toEnum
import com.vibevault.app.utils.StreamClientUtils
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.getAsync
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@androidx.media3.common.util.UnstableApi
@Singleton
class StreamResolver @Inject constructor(
    @ApplicationContext private val context: Context
) : ResolvingDataSource.Resolver {

    private val resolverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val videoIdCache = ConcurrentHashMap<String, String>()
    private val streamUrlCache = StreamUrlCache(maxEntries = 500)
    private val inFlightVideoIdResolutions = ConcurrentHashMap<String, Deferred<String>>()
    private val inFlightResolutions = ConcurrentHashMap<String, Deferred<CachedStreamUrl>>()

    fun onStreamRefused(url: String) {
        streamUrlCache.invalidateByUrl(url)
    }

    fun invalidateCacheForTrack(key: String) {
        val cleanKey = key.split("/").lastOrNull()?.trim() ?: key
        streamUrlCache.invalidate(key)
        streamUrlCache.invalidate(cleanKey)
        videoIdCache.remove(key)
        videoIdCache.remove(cleanKey)
        inFlightResolutions.remove(key)?.cancel()
        inFlightResolutions.remove(cleanKey)?.cancel()
        inFlightVideoIdResolutions.remove(key)?.cancel()
        inFlightVideoIdResolutions.remove(cleanKey)?.cancel()
        Timber.d("StreamResolver invalidated cache for key: $key")
    }

    private fun buildQuery(title: String, artist: String): String {
        val cleanArtist = if (artist.equals("Unknown", ignoreCase = true) || artist.equals("Unknown Artist", ignoreCase = true)) "" else artist
        val cleanTitle = if (title.startsWith("Track ", ignoreCase = true)) "" else title
        return listOf(cleanArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun isYouTubeVideoId(id: String): Boolean =
        id.length == 11 && !id.contains(" ") && !id.contains("?") && !id.contains("=")

    fun preResolve(trackId: String, title: String, artist: String, durationMs: Long = 0L) {
        val cleanTrackId = trackId.split("/").lastOrNull()?.trim() ?: ""
        val query = buildQuery(title, artist)
        if (cleanTrackId.isBlank() && query.isBlank()) return

        if (isYouTubeVideoId(cleanTrackId)) {
            if (streamUrlCache[cleanTrackId] != null || inFlightResolutions.containsKey(cleanTrackId)) return
        } else {
            val cachedVid = videoIdCache[query.ifBlank { cleanTrackId }] ?: videoIdCache[cleanTrackId]
            if (cachedVid != null && (streamUrlCache[cachedVid] != null || inFlightResolutions.containsKey(cachedVid))) {
                return
            }
        }

        resolverScope.launch {
            try {
                val expectedDurationSec = if (durationMs > 0) (durationMs / 1000L).toInt() else null
                val videoId = resolveVideoIdInternal(query, cleanTrackId, expectedDurationSec, title, artist)
                if (videoId.isNotBlank()) {
                    resolveStreamUrlInternal(
                        videoId = videoId,
                        query = query,
                        hintTitle = title,
                        hintArtist = artist,
                        hintDurationSec = expectedDurationSec,
                    )
                    Timber.d("StreamResolver preResolved successfully for: $query / $cleanTrackId -> $videoId")
                }
            } catch (e: Exception) {
                Timber.w("StreamResolver preResolve background task failed for $query / $cleanTrackId: ${e.message}")
            }
        }
    }

    fun preResolve(trackId: String, title: String, artist: String) {
        preResolve(trackId, title, artist, 0L)
    }

    fun preResolve(title: String, artist: String) {
        preResolve("", title, artist, 0L)
    }

    private suspend fun resolveVideoIdInternal(
        query: String,
        cleanTrackId: String,
        expectedDurationSec: Int? = null,
        targetTitle: String? = null,
        targetArtist: String? = null
    ): String {
        val sanitizedId = cleanTrackId.trim().split("/").lastOrNull()?.trim().orEmpty()
        if (isYouTubeVideoId(sanitizedId)) {
            return sanitizedId
        }

        val cacheKey = query.ifBlank { sanitizedId }
        if (cacheKey.isNotBlank()) {
            videoIdCache[cacheKey]?.let { return it }
        }
        if (sanitizedId.isNotBlank()) {
            videoIdCache[sanitizedId]?.let { return it }
        }

        val dedupKey = cacheKey.ifBlank { sanitizedId }
        val deferred = inFlightVideoIdResolutions.computeIfAbsent(dedupKey) {
            resolverScope.async {
                try {
                    val isVersionQuery = com.vibevault.app.utils.TrackMatcher.hasVersionModifier(cacheKey)

                    // Run searchSummary and primary filtered search concurrently to halve latency
                    val (summaryResult, primaryItems) = coroutineScope {
                        val summaryDeferred = async { YouTube.searchSummary(cacheKey).getOrNull() }
                        val filter = if (isVersionQuery) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG
                        val searchDeferred = async { YouTube.search(cacheKey, filter).getOrNull()?.items.orEmpty() }
                        summaryDeferred.await() to searchDeferred.await()
                    }

                    val topResultItems = summaryResult?.summaries
                        ?.find { it.title.equals("Top result", ignoreCase = true) }
                        ?.items.orEmpty()
                    val summaryItems = summaryResult?.summaries?.flatMap { it.items }.orEmpty()
                    val topResultIds = topResultItems.map { it.id }.toSet()

                    var resolvedId: String? = null
                    if (isVersionQuery) {
                        val allCandidates = (topResultItems + primaryItems + summaryItems).distinctBy { it.id }
                        resolvedId = com.vibevault.app.utils.TrackMatcher.selectBestMatch(
                            query = cacheKey,
                            items = allCandidates,
                            expectedDurationSec = expectedDurationSec,
                            targetTitle = targetTitle,
                            targetArtist = targetArtist,
                            topResultIds = topResultIds
                        )?.id
                    } else {
                        val songCandidates = (topResultItems + primaryItems + summaryItems.filterIsInstance<SongItem>()).distinctBy { it.id }
                        if (songCandidates.isNotEmpty()) {
                            val bestSongMatch = com.vibevault.app.utils.TrackMatcher.selectBestMatch(
                                query = cacheKey,
                                items = songCandidates,
                                expectedDurationSec = expectedDurationSec,
                                targetTitle = targetTitle,
                                targetArtist = targetArtist,
                                topResultIds = topResultIds
                            )
                            if (bestSongMatch != null && isYouTubeVideoId(bestSongMatch.id)) {
                                resolvedId = bestSongMatch.id
                            }
                        }
                        if (resolvedId == null) {
                            val videoResult = YouTube.search(cacheKey, YouTube.SearchFilter.FILTER_VIDEO).getOrNull()?.items.orEmpty()
                            val allCandidates = (topResultItems + primaryItems + summaryItems + videoResult).distinctBy { it.id }
                            resolvedId = com.vibevault.app.utils.TrackMatcher.selectBestMatch(
                                query = cacheKey,
                                items = allCandidates,
                                expectedDurationSec = expectedDurationSec,
                                targetTitle = targetTitle,
                                targetArtist = targetArtist,
                                topResultIds = topResultIds
                            )?.id
                        }
                    }

                    val validId = resolvedId?.takeIf { isYouTubeVideoId(it) }
                        ?: throw Exception("No YouTube video ID found for query: '$cacheKey'")

                    if (cacheKey.isNotBlank()) videoIdCache[cacheKey] = validId
                    if (sanitizedId.isNotBlank()) videoIdCache[sanitizedId] = validId
                    validId
                } finally {
                    inFlightVideoIdResolutions.remove(dedupKey)
                }
            }
        }
        return deferred.await()
    }

    private suspend fun resolveStreamUrlInternal(
        videoId: String,
        query: String,
        hintTitle: String? = null,
        hintArtist: String? = null,
        hintDurationSec: Int? = null,
    ): CachedStreamUrl {
        streamUrlCache[videoId]?.let { cached ->
            Timber.d("StreamResolver hit memory cache for videoId: $videoId")
            return cached
        }

        val expectedGen = streamUrlCache.generation(videoId)
        val deferred = inFlightResolutions.computeIfAbsent(videoId) {
            resolverScope.async {
                try {
                    val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                    val currentQuality = context.dataStore.getAsync(AudioQualityKey, AudioQuality.AUTO.name)
                        .toEnum(defaultValue = AudioQuality.AUTO)

                    val result = YTPlayerUtils.playerResponseForPlayback(
                        videoId = videoId,
                        audioQuality = currentQuality,
                        connectivityManager = connectivityManager,
                        context = context,
                        hintTitle = hintTitle,
                        hintArtist = hintArtist,
                        hintDurationSec = hintDurationSec,
                    )

                    val nonNullPlayback = result.getOrNull()
                        ?: throw java.io.IOException("No playable audio stream URL returned for query: '$query'")

                    val streamUrl = nonNullPlayback.streamUrl
                    if (streamUrl.isBlank()) {
                        throw java.io.IOException("Empty stream URL returned for query: '$query'")
                    }

                    val expiresInSec = nonNullPlayback.streamExpiresInSeconds.coerceAtLeast(60)
                    streamUrlCache.put(
                        mediaId = videoId,
                        url = streamUrl,
                        requestHeaders = nonNullPlayback.streamHeaders,
                        clientName = nonNullPlayback.streamClient,
                        expiresInSeconds = (expiresInSec - 60).coerceAtLeast(30),
                        expectedGeneration = expectedGen,
                    )
                    CachedStreamUrl(
                        url = streamUrl,
                        requestHeaders = nonNullPlayback.streamHeaders,
                        clientName = nonNullPlayback.streamClient,
                    )
                } finally {
                    inFlightResolutions.remove(videoId)
                }
            }
        }

        return deferred.await()
    }

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        val resolvedStream: CachedStreamUrl? = if (uri.scheme == "vibevault" && uri.authority == "stream") {
            val rawTrackId = uri.getQueryParameter("id") ?: ""
            val cleanTrackId = rawTrackId.split("/").lastOrNull()?.trim() ?: ""
            val rawTitle = uri.getQueryParameter("title") ?: ""
            val rawArtist = uri.getQueryParameter("artist") ?: ""
            val expectedDurationSec = uri.getQueryParameter("duration")?.toIntOrNull()?.takeIf { it > 0 }

            val query = buildQuery(rawTitle, rawArtist)

            runBlocking {
                try {
                    val videoId = resolveVideoIdInternal(query, cleanTrackId, expectedDurationSec, rawTitle, rawArtist)
                    resolveStreamUrlInternal(
                        videoId = videoId,
                        query = query,
                        hintTitle = rawTitle,
                        hintArtist = rawArtist,
                        hintDurationSec = expectedDurationSec,
                    )
                } catch (e: Exception) {
                    Timber.e(e, "Failed to resolve stream for id=$cleanTrackId, query=$query")
                    if (e is java.io.IOException) throw e
                    else throw java.io.IOException("Failed to resolve stream for id=$cleanTrackId: ${e.message}", e)
                }
            }
        } else {
            null
        }

        val targetStreamUrl = resolvedStream?.url ?: uri.toString()
        val parsedUri = android.net.Uri.parse(targetStreamUrl)
        val host = parsedUri.host.orEmpty()
        val isYouTubeMediaHost = host.endsWith("googlevideo.com") ||
                host.endsWith("googleusercontent.com") ||
                host.endsWith("youtube.com") ||
                host.endsWith("ytimg.com")

        val extraHeaders = resolvedStream?.requestHeaders.orEmpty()
        if (extraHeaders.isNotEmpty() || isYouTubeMediaHost) {
            val headers = mutableMapOf<String, String>()
            headers.putAll(dataSpec.httpRequestHeaders)
            if (extraHeaders.isNotEmpty()) {
                headers.putAll(extraHeaders)
            } else if (isYouTubeMediaHost) {
                val clientParam = parsedUri.getQueryParameter("c")?.trim().orEmpty()
                val userAgent = StreamClientUtils.resolveUserAgent(clientParam)
                val originReferer = StreamClientUtils.resolveOriginReferer(clientParam)
                headers["User-Agent"] = userAgent
                headers["Accept"] = "*/*"
                headers["X-Goog-Api-Format-Version"] = "2"
                originReferer.origin?.let { headers["Origin"] = it }
                originReferer.referer?.let { headers["Referer"] = it }
            }

            return dataSpec.buildUpon()
                .setUri(targetStreamUrl)
                .setHttpRequestHeaders(headers)
                .build()
        }

        return if (targetStreamUrl != uri.toString()) {
            dataSpec.buildUpon().setUri(targetStreamUrl).build()
        } else {
            dataSpec
        }
    }
}
