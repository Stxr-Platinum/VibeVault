package com.vibevault.app.player.media

import android.content.Context
import android.net.ConnectivityManager
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import com.music.innertube.YouTube
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
import com.vibevault.app.constants.AudioQuality
import com.vibevault.app.constants.AudioQualityKey
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.isSpotifyId
import com.vibevault.app.data.youtube.YTPlayerUtils
import com.vibevault.app.extensions.toEnum
import com.vibevault.app.utils.StreamClientUtils
import com.vibevault.app.utils.TrackMatcher
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.getAsync
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The bytes cached for a track came from another file; it has to be opened again on an empty cache. */
internal class StreamSourceChangedException : IOException("Stream source changed")

@androidx.media3.common.util.UnstableApi
@Singleton
class StreamResolver internal constructor(
    private val context: Context,
    private val mediaCache: Lazy<Cache>,
    private val isSpotifyConnected: () -> Boolean,
) : ResolvingDataSource.Resolver {
    @Inject constructor(
        @ApplicationContext context: Context,
        mediaCache: Lazy<Cache>,
        sessionManager: SessionManager,
    ) : this(context, mediaCache, { sessionManager.isSpotifyConnected.value })

    private val resolverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val videoIdCache = ConcurrentHashMap<String, String>()
    private val streamUrlCache = StreamUrlCache(maxEntries = 500)
    private val inFlightResolutions = ConcurrentHashMap<String, Deferred<CachedStreamUrl>>()
    private val youTubeOnlyTracks: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val bestQualityTracks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** While Spotify is connected its songs play in the web player and nowhere else. */
    fun belongsToWebPlayer(mediaId: String): Boolean = isSpotifyId(cleanTrackId(mediaId)) && isSpotifyConnected()

    fun onStreamRefused(url: String) {
        streamUrlCache.invalidateByUrl(url)
    }

    fun invalidateCacheForTrack(key: String) {
        val trackId = cleanTrackId(key)
        for (id in listOfNotNull(trackId, videoIdCache.remove(trackId))) {
            streamUrlCache.invalidate(id)
            inFlightResolutions.remove(id)?.cancel()
        }
        Timber.d("StreamResolver invalidated cache for key: $key")
    }

    /** Forgets the stream that just failed and keeps the next attempt away from the client that served it. */
    fun rejectCurrentStream(mediaId: String) {
        val trackId = cleanTrackId(mediaId)
        listOfNotNull(trackId, videoIdCache[trackId]).forEach(YTPlayerUtils::forceRefreshForVideo)
        invalidateCacheForTrack(trackId)
    }

    /** From now on [mediaId] is served by YouTube only, never JioSaavn. Re-prepare the player to apply it. */
    fun forceOriginalYouTube(mediaId: String) {
        bestQualityTracks.remove(cleanTrackId(mediaId))
        youTubeOnlyTracks.add(cleanTrackId(mediaId))
        invalidateCacheForTrack(mediaId)
    }

    /** From now on [mediaId] plays in the best quality there is, whatever the settings say. Re-prepare the player to apply it. */
    fun preferBestQuality(mediaId: String) {
        youTubeOnlyTracks.remove(cleanTrackId(mediaId))
        bestQualityTracks.add(cleanTrackId(mediaId))
        invalidateCacheForTrack(mediaId)
    }

    /** Deletes the cached audio bytes. Only safe while no player is reading them. */
    fun evictCachedAudio(mediaId: String) {
        mediaCache.get().removeResource(streamCacheKey(mediaId))
    }

    private fun cleanTrackId(id: String): String = id.substringAfterLast('/').trim()

    private fun buildQuery(title: String, artist: String): String {
        val cleanArtist = if (artist.equals("Unknown", ignoreCase = true) || artist.equals("Unknown Artist", ignoreCase = true)) "" else artist
        val cleanTitle = if (title.startsWith("Track ", ignoreCase = true)) "" else title
        return listOf(cleanArtist, cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun isYouTubeVideoId(id: String): Boolean =
        id.length == 11 && !id.contains(" ") && !id.contains("?") && !id.contains("=")

    fun preResolve(trackId: String, title: String, artist: String, durationMs: Long = 0L) {
        if (cleanTrackId(trackId).isBlank() && buildQuery(title, artist).isBlank()) return
        if (belongsToWebPlayer(trackId)) return
        resolverScope.launch {
            val durationSec = (durationMs / 1000L).toInt().takeIf { it > 0 }
            runCatchingCancellable { resolveForTrackFast(trackId, title, artist, durationSec) }
                .onFailure { Timber.w("StreamResolver preResolve failed for $trackId: ${it.message}") }
        }
    }

    fun preResolve(trackId: String, title: String, artist: String) {
        preResolve(trackId, title, artist, 0L)
    }

    fun preResolve(title: String, artist: String) {
        preResolve("", title, artist, 0L)
    }

    /**
     * Playable URL for a track. A YouTube id goes straight to the player endpoint; any other id races a
     * direct JioSaavn match against YouTube search and playback, cancelling the slower one.
     */
    internal suspend fun resolveForTrackFast(
        trackId: String,
        title: String,
        artist: String,
        durationSec: Int?,
    ): CachedStreamUrl {
        val cleanId = cleanTrackId(trackId)
        val key = cleanId.ifBlank { buildQuery(title, artist).replace('/', ' ') }
        if (key.isBlank()) throw IOException("Track has no id and no title")
        streamUrlCache[key]?.let { return it }

        val generation = streamUrlCache.generation(key)
        val deferred = inFlightResolutions.computeIfAbsent(key) {
            resolverScope.async {
                val youTubeOnly = key in youTubeOnlyTracks
                val bestSaavn = if (key in bestQualityTracks) {
                    YTPlayerUtils.resolveSaavnDirect(key, context, title, artist, durationSec, SaavnAudioQuality.QUALITY_320)
                } else null
                val data = when {
                    bestSaavn != null -> bestSaavn
                    isYouTubeVideoId(cleanId) -> resolvePlayback(cleanId, title, artist, durationSec, youTubeOnly, best = key in bestQualityTracks)
                    youTubeOnly -> resolveViaYouTubeSearch(key, title, artist, durationSec)
                    else -> raceFirstSuccess<YTPlayerUtils.PlaybackData>(
                        {
                            resolveSaavnDirectForTrack(key, title, artist, durationSec)
                                ?: throw IOException("No certain JioSaavn match for '$title'")
                        },
                        { resolveViaYouTubeSearch(key, title, artist, durationSec) },
                    )
                }
                if (!isPlayableStreamUrl(data.streamUrl, System.currentTimeMillis())) {
                    throw IOException("Unusable stream URL for '$title'")
                }
                YTPlayerUtils.rememberStream(key, data)
                streamUrlCache.put(
                    mediaId = key,
                    url = data.streamUrl,
                    requestHeaders = data.streamHeaders,
                    clientName = data.streamClient,
                    expiresInSeconds = (data.streamExpiresInSeconds - 60).coerceAtLeast(30),
                    expectedGeneration = generation,
                )
                CachedStreamUrl(data.streamUrl, data.streamHeaders, data.streamClient)
            }
        }
        deferred.invokeOnCompletion { inFlightResolutions.remove(key, deferred) }
        return deferred.await()
    }

    /** JioSaavn stream found from the track's own metadata, or null unless artist, title and duration agree. */
    internal suspend fun resolveSaavnDirectForTrack(
        trackId: String,
        title: String,
        artist: String,
        durationSec: Int?,
    ): YTPlayerUtils.PlaybackData? =
        YTPlayerUtils.resolveSaavnDirect(cleanTrackId(trackId), context, title, artist, durationSec)

    private suspend fun resolveViaYouTubeSearch(
        key: String,
        title: String,
        artist: String,
        durationSec: Int?,
    ): YTPlayerUtils.PlaybackData {
        val videoId = videoIdCache[key]
            ?: searchVideoId(buildQuery(title, artist).ifBlank { key }, title, artist, durationSec)
                .also { videoIdCache[key] = it }
        return resolvePlayback(videoId, title, artist, durationSec, youTubeOnly = true, best = key in bestQualityTracks)
    }

    private suspend fun resolvePlayback(
        videoId: String,
        title: String,
        artist: String,
        durationSec: Int?,
        youTubeOnly: Boolean,
        best: Boolean,
    ): YTPlayerUtils.PlaybackData = YTPlayerUtils.playerResponseForPlayback(
        videoId = videoId,
        audioQuality = if (best) {
            AudioQuality.HIGH
        } else {
            context.dataStore.getAsync(AudioQualityKey, AudioQuality.AUTO.name).toEnum(defaultValue = AudioQuality.AUTO)
        },
        connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager,
        context = context.takeUnless { youTubeOnly || best },
        hintTitle = title,
        hintArtist = artist,
        hintDurationSec = durationSec,
    ).getOrThrow()

    private suspend fun searchItems(query: String, filter: YouTube.SearchFilter): List<YTItem> =
        withTimeoutOrNull(SEARCH_TIMEOUT_MS) { YouTube.search(query, filter).getOrNull()?.items }.orEmpty()

    private suspend fun searchVideoId(query: String, title: String, artist: String, durationSec: Int?): String {
        val isVersionQuery = TrackMatcher.hasVersionModifier(query)

        // Run searchSummary and primary filtered search concurrently to halve latency
        val (summaryResult, primaryItems) = coroutineScope {
            val summaryDeferred = async {
                withTimeoutOrNull(SEARCH_TIMEOUT_MS) { YouTube.searchSummary(query).getOrNull() }
            }
            val searchDeferred = async {
                searchItems(query, if (isVersionQuery) YouTube.SearchFilter.FILTER_VIDEO else YouTube.SearchFilter.FILTER_SONG)
            }
            summaryDeferred.await() to searchDeferred.await()
        }

        val topResultItems = summaryResult?.summaries
            ?.find { it.title.equals("Top result", ignoreCase = true) }
            ?.items.orEmpty()
        val summaryItems = summaryResult?.summaries?.flatMap { it.items }.orEmpty()
        val topResultIds = topResultItems.map { it.id }.toSet()

        fun bestId(candidates: List<YTItem>): String? = TrackMatcher.selectBestMatch(
            query = query,
            items = candidates.distinctBy { it.id },
            expectedDurationSec = durationSec,
            targetTitle = title,
            targetArtist = artist,
            topResultIds = topResultIds,
        )?.id?.takeIf(::isYouTubeVideoId)

        val songId = if (isVersionQuery) {
            bestId(topResultItems + primaryItems + summaryItems)
        } else {
            bestId(topResultItems + primaryItems + summaryItems.filterIsInstance<SongItem>())
                ?: bestId(topResultItems + primaryItems + summaryItems + searchItems(query, YouTube.SearchFilter.FILTER_VIDEO))
        }
        return songId ?: throw IOException("No YouTube video ID found for query: '$query'")
    }

    /**
     * Marks the cached bytes under [key] as coming from [url]'s file. Throws when they came from another
     * file (JioSaavn against YouTube, or another format): appending to those would corrupt the audio.
     */
    private fun claimCacheForSource(key: String, url: String) {
        val cache = mediaCache.get()
        val tag = streamSourceTag(url)
        val metadata = cache.getContentMetadata(key)
        if (metadata.get(SOURCE_TAG_KEY, null as String?) == tag) return

        val hasOtherSource = ContentMetadata.getContentLength(metadata) != C.LENGTH_UNSET.toLong() ||
            cache.getCachedSpans(key).isNotEmpty()
        if (hasOtherSource) cache.removeResource(key)
        val mutations = ContentMetadataMutations().set(SOURCE_TAG_KEY, tag)
        ContentMetadataMutations.setContentLength(mutations, C.LENGTH_UNSET.toLong())
        cache.applyContentMetadataMutations(key, mutations)
        if (hasOtherSource) throw StreamSourceChangedException()
    }

    /** [resolveDataSpec] for the player, which never takes a Spotify song from another source. */
    fun resolveForPlayback(dataSpec: DataSpec): DataSpec {
        val id = dataSpec.uri.takeIf { it.scheme == "vibevault" }?.getQueryParameter("id")
        if (id != null && belongsToWebPlayer(id)) throw IOException("$id plays in the Spotify web player")
        return resolveDataSpec(dataSpec)
    }

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val uri = dataSpec.uri
        val resolvedStream: CachedStreamUrl? = if (uri.scheme == "vibevault" && uri.authority == "stream") {
            val trackId = uri.getQueryParameter("id").orEmpty()
            val title = uri.getQueryParameter("title").orEmpty()
            val artist = uri.getQueryParameter("artist").orEmpty()
            val durationSec = uri.getQueryParameter("duration")?.toIntOrNull()?.takeIf { it > 0 }

            runBlocking {
                try {
                    resolveForTrackFast(trackId, title, artist, durationSec)
                } catch (e: Exception) {
                    Timber.e(e, "Failed to resolve stream for id=$trackId, title=$title")
                    if (e is IOException) throw e
                    else throw IOException("Failed to resolve stream for id=$trackId: ${e.message}", e)
                }
            }
        } else {
            null
        }

        val targetStreamUrl = resolvedStream?.url ?: uri.toString()
        dataSpec.key?.let { claimCacheForSource(it, targetStreamUrl) }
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

    private companion object {
        const val SEARCH_TIMEOUT_MS = 3_500L
        const val SOURCE_TAG_KEY = "vibevault_source"
    }
}
