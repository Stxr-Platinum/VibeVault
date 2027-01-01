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
import com.music.jiosaavn.matcher.SaavnMatcher
import com.vibevault.app.constants.AudioQuality
import com.vibevault.app.constants.AudioQualityKey
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.data.sources.JIOSAAVN_SOURCE
import com.vibevault.app.data.sources.SourceConfig
import com.vibevault.app.data.sources.SourceKind
import com.vibevault.app.data.sources.SourceRegistry
import com.vibevault.app.data.sources.YOUTUBE_SOURCE
import com.vibevault.app.data.sources.addon.AddonClient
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
import kotlinx.coroutines.withContext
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
    private val sources: Lazy<SourceRegistry>,
    private val spotifyPlays: () -> Boolean,
) : ResolvingDataSource.Resolver {
    @Inject constructor(
        @ApplicationContext context: Context,
        mediaCache: Lazy<Cache>,
        sources: Lazy<SourceRegistry>,
    ) : this(context, mediaCache, sources, { sources.get().spotifyPlays.value })

    private val resolverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val videoIdCache = ConcurrentHashMap<String, String>()
    private val streamUrlCache = StreamUrlCache(maxEntries = 500)
    private val inFlightResolutions = ConcurrentHashMap<String, Deferred<CachedStreamUrl>>()
    private val youTubeOnlyTracks: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val bestQualityTracks: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** While Spotify is connected and switched on, its songs play in the web player and nowhere else. */
    fun belongsToWebPlayer(mediaId: String): Boolean = isSpotifyId(cleanTrackId(mediaId)) && spotifyPlays()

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

    /** From now on [mediaId] is served by YouTube only, no other source. Re-prepare the player to apply it. */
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

    /** The sources changed: every song but [currentId] picks its stream again. */
    fun forgetStreams(currentId: String?) {
        val current = currentId?.let(::cleanTrackId)
        (inFlightResolutions.keys - current).forEach { streamUrlCache.invalidate(it.orEmpty()) }
        streamUrlCache.invalidateAll(current)
    }

    /** Whether the cached audio of [mediaId] came from the source called [sourceId]. */
    fun isFrom(mediaId: String, sourceId: String): Boolean = sourceOf(mediaId) == sourceId

    /** The id of the source the cached audio of [mediaId] came from; null when nothing of it was loaded yet. */
    fun sourceOf(mediaId: String): String? = sourceOfKey(streamCacheKey(mediaId))

    private fun sourceOfKey(key: String): String? {
        val metadata = mediaCache.get().getContentMetadata(key)
        return metadata.get(SOURCE_ID_KEY, null as String?)
            // Cached before sources had names, when there was only JioSaavn besides YouTube.
            ?: metadata.get(SOURCE_TAG_KEY, null as String?)?.let { if (it.startsWith("yt:")) YOUTUBE_SOURCE else JIOSAAVN_SOURCE }
    }

    /** Deletes all cached audio of a source that was switched off or removed. */
    suspend fun evictSource(sourceId: String) = withContext(Dispatchers.IO) {
        val cache = mediaCache.get()
        cache.keys.toList().filter { sourceOfKey(it) == sourceId }.forEach(cache::removeResource)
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
     * Playable URL for a track, from the user's sources in their order. A YouTube id goes straight to YouTube's
     * player endpoint; any other id is searched for there.
     */
    internal suspend fun resolveForTrackFast(
        trackId: String,
        title: String,
        artist: String,
        durationSec: Int?,
        forDownload: Boolean = false,
    ): CachedStreamUrl {
        val cleanId = cleanTrackId(trackId)
        val key = cleanId.ifBlank { buildQuery(title, artist).replace('/', ' ') }
        if (key.isBlank()) throw IOException("Track has no id and no title")
        if (forDownload) {
            val enabled = sources.get().enabled()
            val allowed = enabled.filter { it.allowDownloads }
            // The stream that plays may come from an add-on that does not allow downloads.
            if (allowed.size < enabled.size) return findStream(key, cleanId, title, artist, durationSec, allowed).stream
        }
        streamUrlCache[key]?.let { return it }

        val generation = streamUrlCache.generation(key)
        val deferred = inFlightResolutions.computeIfAbsent(key) {
            resolverScope.async {
                val found = findStream(key, cleanId, title, artist, durationSec, sources.get().enabled())
                YTPlayerUtils.rememberStream(key, found.stream.clientName, found.stream.url)
                streamUrlCache.put(
                    mediaId = key,
                    url = found.stream.url,
                    requestHeaders = found.stream.requestHeaders,
                    clientName = found.stream.clientName,
                    expiresInSeconds = (found.expiresInSeconds - 60).coerceAtLeast(30),
                    expectedGeneration = generation,
                )
                found.stream
            }
        }
        deferred.invokeOnCompletion { inFlightResolutions.remove(key, deferred) }
        return deferred.await()
    }

    private class FoundStream(val stream: CachedStreamUrl, val expiresInSeconds: Int)

    private suspend fun findStream(
        key: String,
        videoId: String,
        title: String,
        artist: String,
        durationSec: Int?,
        enabled: List<SourceConfig>,
    ): FoundStream {
        val best = key in bestQualityTracks
        val inOrder = when {
            key in youTubeOnlyTracks -> enabled.filter { it.kind == SourceKind.YOUTUBE }
            best -> enabled.sortedBy { it.kind == SourceKind.YOUTUBE }
            else -> enabled
        }
        return raceInOrder(
            if (best) BEST_HEAD_START_MS else HEAD_START_MS,
            inOrder.map { source ->
                suspend {
                    when (source.kind) {
                        SourceKind.ADDON -> fromAddon(source, key, title, artist, durationSec, best)
                        SourceKind.JIOSAAVN -> YTPlayerUtils.resolveSaavn(
                            key, context, title, artist, durationSec,
                            strict = !isYouTubeVideoId(videoId),
                            quality = SaavnAudioQuality.QUALITY_320.takeIf { best },
                        )?.let { found(it, JIOSAAVN_SOURCE) } ?: throw IOException("No JioSaavn match for '$title'")
                        SourceKind.YOUTUBE -> found(
                            if (isYouTubeVideoId(videoId)) {
                                resolvePlayback(videoId, best)
                            } else {
                                resolveViaYouTubeSearch(key, title, artist, durationSec)
                            },
                        )
                    }
                }
            },
        )
    }

    private fun found(data: YTPlayerUtils.PlaybackData, client: String = data.streamClient): FoundStream {
        if (!isPlayableStreamUrl(data.streamUrl, System.currentTimeMillis())) throw IOException("Unusable stream URL")
        return FoundStream(CachedStreamUrl(data.streamUrl, data.streamHeaders, client), data.streamExpiresInSeconds)
    }

    private suspend fun fromAddon(
        source: SourceConfig,
        key: String,
        title: String,
        artist: String,
        durationSec: Int?,
        best: Boolean,
    ): FoundStream {
        val tier = when (if (best) AudioQuality.HIGH else audioQuality()) {
            AudioQuality.HIGH -> AddonClient.TIER_LOSSLESS
            AudioQuality.AUTO -> if (connectivityManager.isActiveNetworkMetered) AddonClient.TIER_HIGH else AddonClient.TIER_LOSSLESS
            AudioQuality.LOW -> AddonClient.TIER_LOW
        }
        val stream = sources.get().addon(source).find(SaavnMatcher.Target(title, artist, durationSec), tier)
            ?.takeIf { isPlayableStreamUrl(it.url, System.currentTimeMillis()) && !YTPlayerUtils.hasFailed(key, it.url) }
            ?: throw IOException("${source.displayName} has no stream for '$title'")
        return FoundStream(CachedStreamUrl(stream.url, stream.headers, source.id), ADDON_STREAM_SECONDS)
    }

    private suspend fun resolveViaYouTubeSearch(
        key: String,
        title: String,
        artist: String,
        durationSec: Int?,
    ): YTPlayerUtils.PlaybackData {
        val videoId = videoIdCache[key]
            ?: searchVideoId(buildQuery(title, artist).ifBlank { key }, title, artist, durationSec)
                .also { videoIdCache[key] = it }
        return resolvePlayback(videoId, best = key in bestQualityTracks)
    }

    private val connectivityManager: ConnectivityManager
        get() = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private suspend fun audioQuality(): AudioQuality =
        context.dataStore.getAsync(AudioQualityKey, AudioQuality.AUTO.name).toEnum(defaultValue = AudioQuality.AUTO)

    private suspend fun resolvePlayback(videoId: String, best: Boolean): YTPlayerUtils.PlaybackData =
        YTPlayerUtils.playerResponseForPlayback(
            videoId = videoId,
            audioQuality = if (best) AudioQuality.HIGH else audioQuality(),
            connectivityManager = connectivityManager,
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
    private fun claimCacheForSource(key: String, url: String, client: String?) {
        val cache = mediaCache.get()
        val tag = streamSourceTag(url)
        val metadata = cache.getContentMetadata(key)
        if (metadata.get(SOURCE_TAG_KEY, null as String?) == tag) return

        val hasOtherSource = ContentMetadata.getContentLength(metadata) != C.LENGTH_UNSET.toLong() ||
            cache.getCachedSpans(key).isNotEmpty()
        if (hasOtherSource) cache.removeResource(key)
        val mutations = ContentMetadataMutations().set(SOURCE_TAG_KEY, tag)
            // YouTube's client is one of many names; the others are called what the source is.
            .set(SOURCE_ID_KEY, client?.takeUnless { tag.startsWith("yt:") } ?: YOUTUBE_SOURCE)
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

    /** [resolveDataSpec] for a download, which some add-ons do not allow. */
    fun resolveForDownload(dataSpec: DataSpec): DataSpec = resolve(dataSpec, forDownload = true)

    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec = resolve(dataSpec, forDownload = false)

    private fun resolve(dataSpec: DataSpec, forDownload: Boolean): DataSpec {
        val uri = dataSpec.uri
        val resolvedStream: CachedStreamUrl? = if (uri.scheme == "vibevault" && uri.authority == "stream") {
            val trackId = uri.getQueryParameter("id").orEmpty()
            val title = uri.getQueryParameter("title").orEmpty()
            val artist = uri.getQueryParameter("artist").orEmpty()
            val durationSec = uri.getQueryParameter("duration")?.toIntOrNull()?.takeIf { it > 0 }

            runBlocking {
                try {
                    resolveForTrackFast(trackId, title, artist, durationSec, forDownload)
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
        dataSpec.key?.let { claimCacheForSource(it, targetStreamUrl, resolvedStream?.clientName) }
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
        const val SOURCE_ID_KEY = "vibevault_source_id"
        /** How long a source has to itself before the next one starts too. */
        const val HEAD_START_MS = 1_500L
        const val BEST_HEAD_START_MS = 4_000L
        const val ADDON_STREAM_SECONDS = 1_800
    }
}
