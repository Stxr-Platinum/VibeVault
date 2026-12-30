/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.youtube

import android.net.ConnectivityManager
import com.music.innertube.NewPipeExtractor
import com.music.innertube.YouTube
import com.music.innertube.models.YouTubeClient
import com.music.innertube.models.YouTubeClient.Companion.WEB_CREATOR
import com.music.innertube.models.response.PlayerResponse
import com.music.innertube.strategy.ContentAwareFallbackStrategy
import com.music.innertube.strategy.ContentHints
import com.music.jiosaavn.SaavnService
import com.music.jiosaavn.cache.SaavnCache
import com.music.jiosaavn.matcher.SaavnMatcher
import com.music.jiosaavn.models.SaavnSong
import com.vibevault.app.constants.AudioQuality
import com.vibevault.app.constants.EnableSaavnStreamingKey
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.constants.SaavnAudioQualityKey
import com.vibevault.app.player.media.raceFirstSuccess
import com.vibevault.app.player.media.runCatchingCancellable
import com.vibevault.app.utils.BotDetectionMitigator
import com.vibevault.app.utils.PlaybackLogLevel
import com.vibevault.app.utils.PlaybackLogManager
import com.vibevault.app.utils.cipher.CipherDeobfuscator
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.getAsync
import com.vibevault.app.utils.potoken.PoTokenGenerator
import com.vibevault.app.utils.potoken.PoTokenResult
import com.vibevault.app.utils.sabr.EjsNTransformSolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Native clients first: they need no signature, n-transform or poToken. */
private val FAST_CLIENTS = listOf(
    YouTubeClient.VISIONOS,
    YouTubeClient.IOS,
    YouTubeClient.ANDROID_VR_1_65_10,
    YouTubeClient.IPADOS,
    YouTubeClient.ANDROID_VR_1_43_32,
)

internal fun clientKey(client: YouTubeClient): String = "${client.clientName}:${client.clientVersion}"

/** Fast native clients, then [fallbacks]; the client that worked last goes to the front. */
internal fun orderStreamClients(fallbacks: List<YouTubeClient>, preferredKey: String?): List<YouTubeClient> {
    val ordered = (FAST_CLIENTS + fallbacks).distinctBy(::clientKey)
    val preferred = ordered.firstOrNull { clientKey(it) == preferredKey } ?: return ordered
    return listOf(preferred) + (ordered - preferred)
}

private const val LOOSE_TITLE_DRIFT_SEC = 3

/**
 * Stricter than [SaavnMatcher.best]: in a race nothing checks the result afterwards, so the artist and
 * the duration must both agree, and almost exactly when one title merely contains the other.
 */
internal fun isConfidentSaavnMatch(song: SaavnSong, target: SaavnMatcher.Target): Boolean {
    val wantedSec = target.durationSec ?: return false
    val songSec = song.duration ?: return false
    val credits = song.artists.primary.ifEmpty { song.artists.all }.joinToString(", ") { it.name }
    if (!SaavnMatcher.sharesArtist(target.artist, credits)) return false
    val sameTitle = SaavnMatcher.searchableTitle(target.title, target.artist) ==
        SaavnMatcher.searchableTitle(song.name, credits)
    return abs(wantedSec - songSec) <= if (sameTitle) SaavnMatcher.DURATION_LIMIT_SEC else LOOSE_TITLE_DRIFT_SEC
}

object YTPlayerUtils {
    private const val logTag = "YTPlayerUtils"
    private const val TAG = "YTPlayerUtils"
    private const val CLIENT_FAILURE_COOLDOWN_MS = 3L * 60_000L
    private const val TRACK_CLIENT_EXCLUDE_MS = 10L * 60_000L
    private const val SAAVN_RACE_BUDGET_MS = 1_600L
    private const val SAAVN_DIRECT_BUDGET_MS = 3_500L
    private const val CLIENT_TIMEOUT_MS = 4_500L
    private const val NEWPIPE_TIMEOUT_MS = 3_500L
    private const val PRIVATE_TRACK = "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"
    private val AGE_CHECK_STATUSES = setOf("AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED", "CONTENT_CHECK_REQUIRED")

    private val poTokenGenerator = PoTokenGenerator()

    private val newPipeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fallbackStrategy = ContentAwareFallbackStrategy()

    @Volatile
    private var preferredClientKey: String? = null
    private val clientCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val excludedTrackClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private val lastStreamForTrack = ConcurrentHashMap<String, LastStream>()
    private val failedStreamUrls = ConcurrentHashMap<String, MutableSet<String>>()

    private class LastStream(val client: String, val url: String)

    fun rememberStream(trackId: String, data: PlaybackData) {
        lastStreamForTrack[trackId] = LastStream(data.streamClient, data.streamUrl)
    }

    private fun isUsableHintTitle(title: String?): Boolean =
        !title.isNullOrBlank() &&
            !title.startsWith("Track ", ignoreCase = true) &&
            !title.equals("Unknown", ignoreCase = true) &&
            title != "Loading..."

    fun onStreamHttpRefused(url: String, statusCode: Int) {
        if (statusCode != 401 && statusCode != 403 && statusCode != 404 && statusCode != 410) return
        lastStreamForTrack.entries.filter { it.value.url == url }.forEach { rejectLastStream(it.key) }
    }

    private fun rejectLastStream(trackId: String) {
        val last = lastStreamForTrack.remove(trackId) ?: return
        failedStreamUrls.getOrPut(trackId) { ConcurrentHashMap.newKeySet() }.add(last.url)
        excludeClientForTrack(trackId, last.client)
    }

    private fun excludeClientForTrack(videoId: String, clientIdOrName: String) {
        if (excludedTrackClients.size >= 128 && !excludedTrackClients.containsKey(videoId)) {
            excludedTrackClients.clear()
        }
        val map = excludedTrackClients.getOrPut(videoId) { ConcurrentHashMap() }
        val expiry = System.currentTimeMillis() + TRACK_CLIENT_EXCLUDE_MS
        map[clientIdOrName.uppercase(Locale.ROOT)] = expiry
        val pref = preferredClientKey
        if (pref != null && pref.startsWith(clientIdOrName, ignoreCase = true)) {
            preferredClientKey = null
        }
    }

    private fun isClientExcludedForTrack(videoId: String, client: YouTubeClient, nowMs: Long): Boolean {
        val map = excludedTrackClients[videoId] ?: return false
        map.entries.removeIf { it.value <= nowMs }
        val keyUpper = clientKey(client).uppercase(Locale.ROOT)
        val nameUpper = client.clientName.uppercase(Locale.ROOT)
        return (map[keyUpper] ?: 0L) > nowMs || (map[nameUpper] ?: 0L) > nowMs
    }

    data class PlaybackData(
        val audioConfig: PlayerResponse.PlayerConfig.AudioConfig?,
        val videoDetails: PlayerResponse.VideoDetails?,
        val playbackTracking: PlayerResponse.PlaybackTracking?,
        val format: PlayerResponse.StreamingData.Format,
        val streamUrl: String,
        val streamExpiresInSeconds: Int,
        val streamClient: String = "unknown",
        val streamHeaders: Map<String, String> = emptyMap(),
        /** True when the stream is sourced from JioSaavn (not YouTube). */
        val isSaavnStream: Boolean = false,
    )

    suspend fun playerResponseForPlayback(
        videoId: String,
        playlistId: String? = null,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
        context: android.content.Context? = null,
        contentHints: ContentHints = ContentHints(),
        hintTitle: String? = null,
        hintArtist: String? = null,
        hintDurationSec: Int? = null,
    ): Result<PlaybackData> {
        val saavnContext = context?.takeIf { it.dataStore.getAsync(EnableSaavnStreamingKey, true) }
        if (saavnContext != null) {
            resolveSaavnFromCacheOnly(videoId, saavnContext, hintDurationSec)?.let {
                rememberStream(videoId, it)
                return Result.success(it)
            }
        }

        suspend fun fromYouTube() =
            resolvePlaybackData(videoId, playlistId, audioQuality, connectivityManager, contentHints)

        var result = if (saavnContext != null && isUsableHintTitle(hintTitle)) {
            runCatchingCancellable {
                raceFirstSuccess<PlaybackData>(
                    {
                        withTimeoutOrNull(SAAVN_RACE_BUDGET_MS) {
                            resolveSaavnFast(videoId, saavnContext, hintTitle.orEmpty(), hintArtist, hintDurationSec, strict = false)
                        } ?: throw IOException("No JioSaavn match")
                    },
                    { fromYouTube().getOrThrow() },
                )
            }
        } else {
            fromYouTube()
        }

        if (result.isFailure && YouTube.cookie == null) {
            Timber.tag(TAG).w("Playback failed for guest. Rotating session and retrying...")
            PlaybackLogManager.log(PlaybackLogLevel.BOT, "Playback failed for guest", "Triggering bot detection mitigation")
            BotDetectionMitigator.rotateGuestSession()
            result = fromYouTube()
        }

        return result.onSuccess {
            rememberStream(videoId, it)
            BotDetectionMitigator.notifyPlaybackSuccess()
        }
    }

    /** JioSaavn lookup straight from track metadata, without a YouTube id. Null unless the match is certain. */
    suspend fun resolveSaavnDirect(
        trackId: String,
        context: android.content.Context,
        title: String,
        artist: String,
        durationSec: Int?,
        quality: SaavnAudioQuality? = null,
    ): PlaybackData? {
        if (durationSec == null || !isUsableHintTitle(title)) return null
        if (!context.dataStore.getAsync(EnableSaavnStreamingKey, true)) return null
        return withTimeoutOrNull(SAAVN_DIRECT_BUDGET_MS) {
            resolveSaavnFast(trackId, context, title, artist, durationSec, strict = true, quality)
        }
    }

    private suspend fun resolveSaavnFromCacheOnly(
        videoId: String,
        context: android.content.Context,
        hintDurationSec: Int?,
    ): PlaybackData? {
        val bestSong = SaavnCache.getMatchedSong(videoId) ?: return null
        val quality = saavnQuality(context)
        val url = SaavnCache.getStreamUrl(bestSong.id, quality.toApiValue())
            ?: SaavnService.selectBestUrl(bestSong.downloadUrl, quality.toApiValue())
            ?: return null
        if (failedStreamUrls[videoId]?.contains(url) == true) return null
        return buildSaavnPlaybackData(bestSong, url, quality, hintDurationSec)
    }

    private suspend fun saavnQuality(context: android.content.Context): SaavnAudioQuality {
        val name = context.dataStore.getAsync(SaavnAudioQualityKey, SaavnAudioQuality.QUALITY_320.name)
        return SaavnAudioQuality.entries.firstOrNull { it.name == name } ?: SaavnAudioQuality.QUALITY_320
    }

    private fun buildSaavnPlaybackData(
        bestSong: SaavnSong,
        resolvedUrl: String,
        quality: SaavnAudioQuality,
        resolvedDuration: Int?,
    ): PlaybackData {
        val bitrateBps = when (quality) {
            SaavnAudioQuality.QUALITY_320 -> 320_000
            SaavnAudioQuality.QUALITY_160 -> 160_000
            SaavnAudioQuality.QUALITY_96 -> 96_000
        }
        val durSec = resolvedDuration ?: bestSong.duration
        val contentLength = durSec?.let { dur -> dur.toLong() * (bitrateBps / 8L) }
        return PlaybackData(
            audioConfig = null,
            videoDetails = null,
            playbackTracking = null,
            format = PlayerResponse.StreamingData.Format(
                itag = when (quality) {
                    SaavnAudioQuality.QUALITY_320 -> 141
                    SaavnAudioQuality.QUALITY_160 -> 140
                    SaavnAudioQuality.QUALITY_96 -> 139
                },
                url = resolvedUrl,
                mimeType = "audio/mp4; codecs=\"mp4a.40.2\"",
                bitrate = bitrateBps,
                width = null,
                height = null,
                contentLength = contentLength,
                quality = quality.toApiValue(),
                fps = null,
                qualityLabel = null,
                averageBitrate = null,
                audioQuality = quality.toApiValue(),
                approxDurationMs = null,
                audioSampleRate = null,
                audioChannels = null,
                loudnessDb = null,
                lastModified = null,
                signatureCipher = null,
                cipher = null,
                audioTrack = null
            ),
            streamUrl = resolvedUrl,
            streamExpiresInSeconds = 3600,
            streamClient = "JioSaavn",
            streamHeaders = emptyMap(),
            isSaavnStream = true
        )
    }

    private suspend fun resolveSaavnFast(
        trackId: String,
        context: android.content.Context,
        title: String,
        artist: String?,
        durationSec: Int?,
        strict: Boolean,
        wantedQuality: SaavnAudioQuality? = null,
    ): PlaybackData? {
        val quality = wantedQuality ?: saavnQuality(context)
        val bestSong = SaavnCache.getMatchedSong(trackId)
            ?: findSaavnSong(
                SaavnMatcher.Target(
                    title = title,
                    artist = artist?.takeUnless {
                        it.equals("Unknown", ignoreCase = true) || it.equals("Unknown Artist", ignoreCase = true)
                    }.orEmpty(),
                    durationSec = durationSec?.takeIf { it > 0 },
                ),
                strict,
            )?.also { SaavnCache.putMatchedSong(trackId, it) }
            ?: return null

        val url = SaavnCache.getStreamUrl(bestSong.id, quality.toApiValue())
            ?: SaavnService.selectBestUrl(bestSong.downloadUrl, quality.toApiValue())
            ?: SaavnService.getBestStreamUrl(bestSong.id, quality.toApiValue())
        if (url.isNullOrBlank() || failedStreamUrls[trackId]?.contains(url) == true) return null
        return buildSaavnPlaybackData(bestSong, url, quality, durationSec)
    }

    private suspend fun findSaavnSong(target: SaavnMatcher.Target, strict: Boolean): SaavnSong? = coroutineScope {
        SaavnMatcher.queries(target)
            .map { query -> async { SaavnService.searchSongs(query).getOrNull().orEmpty() } }
            .awaitAll()
            .firstNotNullOfOrNull { songs ->
                SaavnMatcher.best(if (strict) songs.filter { isConfidentSaavnMatch(it, target) } else songs, target)
            }
    }

    private class Candidate(
        val client: YouTubeClient,
        val response: PlayerResponse,
        val format: PlayerResponse.StreamingData.Format,
        val url: String,
        val expiresInSeconds: Int,
    )

    private fun availableClients(videoId: String, hints: ContentHints): List<YouTubeClient> {
        val nowMs = System.currentTimeMillis()
        val ordered = orderStreamClients(fallbackStrategy.resolveClients(hints), preferredClientKey)
        val usable = ordered.filter { !isClientExcludedForTrack(videoId, it, nowMs) }
        return usable.filter { (clientCooldownUntilMs[clientKey(it)] ?: 0L) <= nowMs }
            // All of them cooling down: retry the ones that have cooled the longest first.
            .ifEmpty { usable.ifEmpty { ordered }.sortedBy { clientCooldownUntilMs[clientKey(it)] ?: 0L } }
    }

    private suspend fun resolvePlaybackData(
        videoId: String,
        playlistId: String?,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
        contentHints: ContentHints,
    ): Result<PlaybackData> = runCatchingCancellable {
        Timber.tag(logTag).d("Fetching player response for videoId: $videoId, playlistId: $playlistId")
        PlaybackLogManager.log(PlaybackLogLevel.INFO, "Resolving playback data", "Video: $videoId")

        val isLoggedIn = YouTube.cookie != null
        val sessionId = if (isLoggedIn) YouTube.dataSyncId else YouTube.visitorData

        var signatureTimestamp: Int? = null
        var signatureTimestampFetched = false
        var poToken: PoTokenResult? = null

        val tried = HashSet<String>()
        val queue = ArrayDeque(availableClients(videoId, contentHints))
        var firstResponse: PlayerResponse? = null
        var ageRestricted = false
        var unreachable: Candidate? = null
        var selected: Candidate? = null

        while (selected == null) {
            val client = queue.removeFirstOrNull() ?: break
            if (!tried.add(clientKey(client))) continue
            if (client.loginRequired && !isLoggedIn) continue
            if (client.requirePoToken && poToken == null) continue

            if (client.useWebPoTokens && poToken == null && sessionId != null) {
                poToken = runCatchingCancellable {
                    runInterruptible(Dispatchers.IO) { poTokenGenerator.getWebClientPoToken(videoId, sessionId) }
                }.getOrNull()
            }
            val sendSignatureTimestamp = client.useSignatureTimestamp && !ageRestricted
            if (sendSignatureTimestamp && !signatureTimestampFetched) {
                signatureTimestamp = newPipe { NewPipeExtractor.getSignatureTimestamp(videoId).getOrNull() }
                signatureTimestampFetched = true
            }

            val clientTimestamp = if (sendSignatureTimestamp) signatureTimestamp else null
            val clientPoToken = if (client.useWebPoTokens) poToken?.playerRequestPoToken else null
            val response = withTimeoutOrNull(CLIENT_TIMEOUT_MS) {
                YouTube.player(videoId, playlistId, client, clientTimestamp, clientPoToken).getOrNull()
            }
            currentCoroutineContext().ensureActive()
            val status = response?.playabilityStatus?.status

            if (response != null && firstResponse == null) {
                firstResponse = response
                ageRestricted = status in AGE_CHECK_STATUSES
                val videoType = response.videoDetails?.musicVideoType.orEmpty()
                val hints = contentHints.copy(
                    isExplicit = contentHints.isExplicit == true || ageRestricted,
                    isKidsContent = contentHints.isKidsContent
                        ?: videoType.contains("KIDS", ignoreCase = true).takeIf { it },
                    isLive = contentHints.isLive
                        ?: videoType.contains("LIVE", ignoreCase = true).takeIf { it },
                    isUploaded = videoType == PRIVATE_TRACK,
                )
                queue.clear()
                queue.addAll(availableClients(videoId, hints))
                if (ageRestricted && isLoggedIn) queue.addFirst(WEB_CREATOR)
            }

            if (response == null || status != "OK") {
                // Other statuses are about this track, so they must not slow down the next one.
                if (response == null || status == "LOGIN_REQUIRED") coolDown(client)
                continue
            }

            val format = findFormat(response, audioQuality, connectivityManager) ?: continue
            val expiresInSeconds = response.streamingData?.expiresInSeconds ?: continue
            var url = findUrlOrNull(format, videoId, response, skipNewPipe = ageRestricted) ?: continue
            if (client.isWeb) url = transformN(url)
            if (client.useWebPoTokens) {
                poToken?.streamingDataPoToken?.let { url += (if ("?" in url) "&" else "?") + "pot=$it" }
            }
            if (failedStreamUrls[videoId]?.contains(url) == true) {
                excludeClientForTrack(videoId, clientKey(client))
                continue
            }

            val candidate = Candidate(client, response, format, url, expiresInSeconds)
            if (response.videoDetails?.musicVideoType == PRIVATE_TRACK) {
                selected = candidate
                break
            }

            val verdict = StreamHealthProber.probe(url, client.streamHeaders())
            if (verdict == StreamHealthProber.Verdict.OK) {
                selected = candidate
            } else {
                if (verdict == StreamHealthProber.Verdict.UNREACHABLE && unreachable == null) unreachable = candidate
                if (client.useWebPoTokens) {
                    val retransformed = runCatchingCancellable { CipherDeobfuscator.transformNParamInUrl(url) }.getOrDefault(url)
                    if (retransformed != url &&
                        StreamHealthProber.probe(retransformed, client.streamHeaders()) == StreamHealthProber.Verdict.OK
                    ) {
                        selected = Candidate(client, response, format, retransformed, expiresInSeconds)
                    }
                }
            }

            if (selected != null) {
                preferredClientKey = clientKey(client)
                clientCooldownUntilMs.remove(clientKey(client))
            } else {
                coolDown(client)
                excludeClientForTrack(videoId, clientKey(client))
            }
        }

        val stream = selected ?: unreachable ?: throw IOException("Bad stream player response or non-playable format")
        PlaybackData(
            audioConfig = (stream.response.playerConfig ?: firstResponse?.playerConfig)?.audioConfig,
            videoDetails = stream.response.videoDetails ?: firstResponse?.videoDetails,
            playbackTracking = stream.response.playbackTracking ?: firstResponse?.playbackTracking,
            format = stream.format,
            streamUrl = stream.url,
            streamExpiresInSeconds = stream.expiresInSeconds,
            streamClient = clientKey(stream.client),
            streamHeaders = stream.client.streamHeaders(),
        )
    }

    private fun coolDown(client: YouTubeClient) {
        clientCooldownUntilMs[clientKey(client)] = System.currentTimeMillis() + CLIENT_FAILURE_COOLDOWN_MS
    }

    private suspend fun transformN(url: String): String = runCatchingCancellable {
        var transformed = EjsNTransformSolver.transformNParamInUrl(url)
        if (transformed == url) transformed = CipherDeobfuscator.transformNParamInUrl(url)
        if (transformed == url) transformed = com.music.innertube.pages.YouTubeExtractor.deobfuscateUrlNParam(url)
        transformed
    }.onFailure { Timber.tag(logTag).w(it, "N-transform failed") }.getOrDefault(url)

    /** NewPipe blocks its thread, so the wait is what is bounded; the thread is interrupted and left behind. */
    private suspend fun <T> newPipe(block: () -> T): T? = withTimeoutOrNull(NEWPIPE_TIMEOUT_MS) {
        val work = newPipeScope.async { runInterruptible(block = block) }
        try {
            runCatchingCancellable { work.await() }.getOrNull()
        } finally {
            work.cancel()
        }
    }

    private fun YouTubeClient.streamHeaders(): Map<String, String> =
        buildMap {
            put("User-Agent", userAgent)
            put("Accept", "*/*")
            put("Accept-Language", "en-US,en;q=0.9")

            when {
                !isWeb -> Unit
                clientName == "WEB_REMIX" -> {
                    put("Referer", "https://music.youtube.com/")
                    put("Origin", "https://music.youtube.com")
                }
                clientName == "WEB_CREATOR" -> {
                    put("Referer", "https://studio.youtube.com/")
                    put("Origin", "https://studio.youtube.com")
                }
                else -> {
                    put("Referer", "https://www.youtube.com/")
                    put("Origin", "https://www.youtube.com")
                }
            }
        }

    private fun findFormat(
        playerResponse: PlayerResponse,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
    ): PlayerResponse.StreamingData.Format? {
        return playerResponse.streamingData?.adaptiveFormats
            ?.filter { it.isAudio && it.isOriginal }
            ?.maxByOrNull {
                it.bitrate * when (audioQuality) {
                    AudioQuality.AUTO -> if (connectivityManager.isActiveNetworkMetered) -1 else 1
                    AudioQuality.HIGH -> 1
                    AudioQuality.LOW -> -1
                } + (if (it.mimeType.startsWith("audio/webm")) 10240 else 0)
            }
    }

    private suspend fun findUrlOrNull(
        format: PlayerResponse.StreamingData.Format,
        videoId: String,
        playerResponse: PlayerResponse,
        skipNewPipe: Boolean = false
    ): String? {
        if (!format.url.isNullOrEmpty()) {
            return format.url
        }

        val signatureCipher = format.signatureCipher ?: format.cipher
        if (!signatureCipher.isNullOrEmpty()) {
            val customDeobfuscatedUrl = CipherDeobfuscator.deobfuscateStreamUrl(signatureCipher, videoId)
            if (!customDeobfuscatedUrl.isNullOrEmpty()) {
                return customDeobfuscatedUrl
            }
        }

        if (skipNewPipe) return null

        val deobfuscatedUrl = newPipe { NewPipeExtractor.getStreamUrl(format, videoId) }
        if (deobfuscatedUrl != null) return deobfuscatedUrl

        val streamUrls = newPipe { YouTube.getNewPipeStreamUrls(videoId) }.orEmpty()
        if (streamUrls.isNotEmpty()) {
            val streamUrl = streamUrls.find { it.first == format.itag }?.second
            if (streamUrl != null) return streamUrl

            val audioStream = streamUrls.find { urlPair ->
                playerResponse.streamingData?.adaptiveFormats?.any {
                    it.itag == urlPair.first && it.isAudio
                } == true
            }?.second

            if (audioStream != null) return audioStream
        }

        return null
    }

    fun forceRefreshForVideo(videoId: String) {
        val cleanId = videoId.split("/").lastOrNull()?.trim() ?: videoId
        rejectLastStream(cleanId)
        Timber.tag(logTag).d("Force refreshed & excluded failed client for videoId=$cleanId")
    }
}
