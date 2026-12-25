/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.youtube

import android.net.ConnectivityManager
import com.music.innertube.NewPipeExtractor
import com.music.innertube.YouTube
import com.music.innertube.models.IpVersion
import com.music.innertube.models.WatchEndpoint
import com.music.innertube.models.YouTubeClient
import com.music.innertube.models.YouTubeClient.Companion.ANDROID_VR_1_43_32
import com.music.innertube.models.YouTubeClient.Companion.WEB_CREATOR
import com.music.innertube.models.YouTubeClient.Companion.WEB_REMIX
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
import com.vibevault.app.network.StreamNetwork
import com.vibevault.app.utils.BotDetectionMitigator
import com.vibevault.app.utils.PlaybackLogLevel
import com.vibevault.app.utils.PlaybackLogManager
import com.vibevault.app.utils.cipher.CipherDeobfuscator
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.getAsync
import com.vibevault.app.utils.potoken.PoTokenGenerator
import com.vibevault.app.utils.potoken.PoTokenResult
import com.vibevault.app.utils.sabr.EjsNTransformSolver
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object YTPlayerUtils {
    private const val logTag = "YTPlayerUtils"
    private const val TAG = "YTPlayerUtils"
    private const val CLIENT_FAILURE_COOLDOWN_MS = 3L * 60_000L
    private const val TRACK_CLIENT_EXCLUDE_MS = 10L * 60_000L
    private const val SAAVN_RACE_BUDGET_MS = 1_600L
    private const val SAAVN_GRACE_AFTER_YT_MS = 350L

    private val poTokenGenerator = PoTokenGenerator()

    private val MAIN_CLIENT: YouTubeClient = ANDROID_VR_1_43_32
    private val fallbackStrategy = ContentAwareFallbackStrategy()

    @Volatile
    private var preferredClientKey: String? = null
    private val clientCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val excludedTrackClients = ConcurrentHashMap<String, ConcurrentHashMap<String, Long>>()
    private val lastClientUsedForTrack = ConcurrentHashMap<String, String>()
    private val failedStreamUrls = ConcurrentHashMap<String, MutableSet<String>>()

    private fun clientKey(client: YouTubeClient): String = "${client.clientName}:${client.clientVersion}"

    private fun isUsableHintTitle(title: String?): Boolean =
        !title.isNullOrBlank() &&
            !title.startsWith("Track ", ignoreCase = true) &&
            !title.equals("Unknown", ignoreCase = true) &&
            title != "Loading..."

    fun onStreamHttpRefused(url: String, statusCode: Int) {
        if (statusCode != 401 && statusCode != 403 && statusCode != 404 && statusCode != 410) return
        val cParam = runCatching { url.toHttpUrlOrNull()?.queryParameter("c")?.uppercase(Locale.ROOT) }.getOrNull()
        lastClientUsedForTrack.entries.forEach { (vid, clientName) ->
            if (cParam == null || clientName.startsWith(cParam, ignoreCase = true)) {
                failedStreamUrls.getOrPut(vid) { ConcurrentHashMap.newKeySet() }.add(url)
                excludeClientForTrack(vid, clientName)
            }
        }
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
        if (context != null) {
            val saavnEnabled = context.dataStore.getAsync(EnableSaavnStreamingKey, true)
            if (saavnEnabled) {
                // 1. Instant <1ms cache hit path
                val cachedSaavn = resolveSaavnFromCacheOnly(videoId, context, hintDurationSec)
                if (cachedSaavn != null) {
                    return Result.success(cachedSaavn)
                }

                // 2. When track title hint is known, race JioSaavn (parallel queries, tight budget)
                //    concurrently with YouTube so a JioSaavn miss adds ZERO sequential wait time.
                if (isUsableHintTitle(hintTitle)) {
                    val raced = coroutineScope {
                        val saavnDeferred = async {
                            withTimeoutOrNull(SAAVN_RACE_BUDGET_MS) {
                                resolveSaavnFast(
                                    videoId = videoId,
                                    playlistId = playlistId,
                                    context = context,
                                    hintTitle = hintTitle,
                                    hintArtist = hintArtist,
                                    hintDurationSec = hintDurationSec,
                                )
                            }
                        }
                        val ytDeferred = async {
                            resolvePlaybackData(videoId, playlistId, audioQuality, connectivityManager, contentHints)
                        }

                        val ytResult = ytDeferred.await()
                        val saavnResult = if (ytResult.isSuccess) {
                            withTimeoutOrNull(SAAVN_GRACE_AFTER_YT_MS) { saavnDeferred.await() }
                        } else {
                            saavnDeferred.await()
                        }
                        saavnDeferred.cancel()

                        if (saavnResult != null) {
                            Result.success(saavnResult)
                        } else {
                            ytResult
                        }
                    }

                    if (raced.isFailure && YouTube.cookie == null) {
                        Timber.tag(TAG).w("Playback failed for guest. Rotating session and retrying...")
                        PlaybackLogManager.log(PlaybackLogLevel.BOT, "Playback failed for guest", "Triggering bot detection mitigation")
                        BotDetectionMitigator.rotateGuestSession()
                        val retryResult = resolvePlaybackData(videoId, playlistId, audioQuality, connectivityManager, contentHints)
                        retryResult.onSuccess { BotDetectionMitigator.notifyPlaybackSuccess() }
                        return retryResult
                    }
                    raced.onSuccess { BotDetectionMitigator.notifyPlaybackSuccess() }
                    return raced
                }
            }
        }

        val firstAttempt = resolvePlaybackData(videoId, playlistId, audioQuality, connectivityManager, contentHints)

        if (firstAttempt.isFailure && YouTube.cookie == null) {
            Timber.tag(TAG).w("Playback failed for guest. Rotating session and retrying...")
            PlaybackLogManager.log(PlaybackLogLevel.BOT, "Playback failed for guest", "Triggering bot detection mitigation")
            BotDetectionMitigator.rotateGuestSession()
            val retryResult = resolvePlaybackData(videoId, playlistId, audioQuality, connectivityManager, contentHints)
            retryResult.onSuccess { BotDetectionMitigator.notifyPlaybackSuccess() }
            return retryResult
        }

        firstAttempt.onSuccess { BotDetectionMitigator.notifyPlaybackSuccess() }
        return firstAttempt
    }

    private suspend fun resolveSaavnFromCacheOnly(
        videoId: String,
        context: android.content.Context,
        hintDurationSec: Int?,
    ): PlaybackData? = runCatching {
        val bestSong = SaavnCache.getMatchedSong(videoId) ?: return@runCatching null
        val qualityKey = context.dataStore.getAsync(SaavnAudioQualityKey, SaavnAudioQuality.QUALITY_320.name)
        val quality = runCatching { SaavnAudioQuality.valueOf(qualityKey) }
            .getOrDefault(SaavnAudioQuality.QUALITY_320)
        var resolvedUrl = SaavnCache.getStreamUrl(bestSong.id, quality.toApiValue())
        if (resolvedUrl.isNullOrBlank()) {
            resolvedUrl = SaavnService.selectBestUrl(bestSong.downloadUrl, quality.toApiValue())
            if (!resolvedUrl.isNullOrBlank()) {
                SaavnCache.putStreamUrl(bestSong.id, quality.toApiValue(), resolvedUrl)
            }
        }
        if (resolvedUrl.isNullOrBlank()) return@runCatching null
        if (failedStreamUrls[videoId]?.contains(resolvedUrl) == true) return@runCatching null
        buildSaavnPlaybackData(bestSong, resolvedUrl, quality, hintDurationSec, null)
    }.getOrNull()

    private fun buildSaavnPlaybackData(
        bestSong: SaavnSong,
        resolvedUrl: String,
        quality: SaavnAudioQuality,
        resolvedDuration: Int?,
        meta: PlayerResponse?,
    ): PlaybackData {
        val bitrateBps = when (quality) {
            SaavnAudioQuality.QUALITY_320 -> 320_000
            SaavnAudioQuality.QUALITY_160 -> 160_000
            SaavnAudioQuality.QUALITY_96 -> 96_000
        }
        val durSec = resolvedDuration ?: bestSong.duration
        val contentLength = durSec?.let { dur -> dur.toLong() * (bitrateBps / 8L) }
        return PlaybackData(
            audioConfig = meta?.playerConfig?.audioConfig,
            videoDetails = meta?.videoDetails,
            playbackTracking = meta?.playbackTracking,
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
        videoId: String,
        playlistId: String?,
        context: android.content.Context,
        hintTitle: String?,
        hintArtist: String?,
        hintDurationSec: Int?,
    ): PlaybackData? = runCatching {
        val qualityKey = context.dataStore.getAsync(SaavnAudioQualityKey, SaavnAudioQuality.QUALITY_320.name)
        val quality = runCatching { SaavnAudioQuality.valueOf(qualityKey) }
            .getOrDefault(SaavnAudioQuality.QUALITY_320)

        // 1. Fast in-memory match cache hit (<5ms)
        var bestSong: SaavnSong? = SaavnCache.getMatchedSong(videoId)

        var resolvedTitle = hintTitle?.takeIf {
            it.isNotBlank() && !it.startsWith("Track ") && it != "Unknown" && it != "Loading..."
        }
        var resolvedArtist = hintArtist?.takeIf {
            it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) && !it.equals("Unknown Artist", ignoreCase = true)
        }
        var resolvedDuration = hintDurationSec?.takeIf { it > 0 }
        var albumName = ""
        var meta: PlayerResponse? = null

        if (bestSong == null) {
            // Only hit YouTube metadata endpoints when caller didn't supply usable track hints
            if (resolvedTitle.isNullOrBlank()) {
                val (currentSong, fetchedMeta) = coroutineScope {
                    val nextDeferred = async {
                        val nextResult = YouTube.next(WatchEndpoint(videoId = videoId)).getOrNull()
                        nextResult?.items?.getOrNull(nextResult.currentIndex ?: 0)
                            ?: nextResult?.items?.firstOrNull()
                    }
                    val metaDeferred = async {
                        playerResponseForMetadata(videoId, playlistId).getOrNull()
                    }
                    nextDeferred.await() to metaDeferred.await()
                }
                meta = fetchedMeta
                resolvedTitle = currentSong?.title ?: meta?.videoDetails?.title
                resolvedArtist = if (currentSong?.artists?.isNotEmpty() == true) {
                    currentSong.artists.joinToString(", ") { it.name }
                } else {
                    meta?.videoDetails?.author?.trim()
                }
                resolvedDuration = currentSong?.duration ?: meta?.videoDetails?.lengthSeconds?.toIntOrNull()
                albumName = currentSong?.album?.name.orEmpty()
            }

            val title = resolvedTitle.orEmpty()
            if (title.isBlank()) return@runCatching null

            val target = SaavnMatcher.Target(
                title = title,
                artist = resolvedArtist.orEmpty(),
                durationSec = resolvedDuration,
                album = albumName.ifBlank { null },
                isVideo = false,
            )

            val queries = SaavnMatcher.queries(target)
            if (queries.size <= 1) {
                for (query in queries) {
                    val rawSongs = SaavnService.searchSongs(query).getOrNull()
                    if (!rawSongs.isNullOrEmpty()) {
                        val matched = SaavnMatcher.best(rawSongs, target)
                        if (matched != null) {
                            bestSong = matched
                            break
                        }
                    }
                }
            } else {
                // Run candidate JioSaavn queries concurrently to halve search latency
                val queryResults = coroutineScope {
                    queries.map { q ->
                        async { q to SaavnService.searchSongs(q).getOrNull() }
                    }.map { it.await() }
                }
                for ((_, rawSongs) in queryResults) {
                    if (!rawSongs.isNullOrEmpty()) {
                        val matched = SaavnMatcher.best(rawSongs, target)
                        if (matched != null) {
                            bestSong = matched
                            break
                        }
                    }
                }
            }

            if (bestSong != null) {
                SaavnCache.putMatchedSong(videoId, bestSong)
            }
        }

        if (bestSong == null) return@runCatching null

        // 2. Resolve stream URL (check SaavnCache first)
        var resolvedUrl = SaavnCache.getStreamUrl(bestSong.id, quality.toApiValue())
        if (resolvedUrl.isNullOrBlank()) {
            resolvedUrl = SaavnService.selectBestUrl(bestSong.downloadUrl, quality.toApiValue())
            if (resolvedUrl.isNullOrBlank()) {
                resolvedUrl = SaavnService.getBestStreamUrl(bestSong.id, quality.toApiValue())
            }
            if (!resolvedUrl.isNullOrBlank()) {
                SaavnCache.putStreamUrl(bestSong.id, quality.toApiValue(), resolvedUrl)
            }
        }

        if (resolvedUrl.isNullOrBlank()) return@runCatching null

        // 3. Estimate content length instantaneously without a blocking HTTP ping
        val bitrateBps = when (quality) {
            SaavnAudioQuality.QUALITY_320 -> 320_000
            SaavnAudioQuality.QUALITY_160 -> 160_000
            SaavnAudioQuality.QUALITY_96 -> 96_000
        }
        val durSec = resolvedDuration ?: bestSong.duration
        val contentLength = durSec?.let { dur -> dur.toLong() * (bitrateBps / 8L) }

        PlaybackData(
            audioConfig = meta?.playerConfig?.audioConfig,
            videoDetails = meta?.videoDetails,
            playbackTracking = meta?.playbackTracking,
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
    }.getOrNull()

    private suspend fun resolvePlaybackData(
        videoId: String,
        playlistId: String? = null,
        audioQuality: AudioQuality,
        connectivityManager: ConnectivityManager,
        contentHints: ContentHints = ContentHints(),
    ): Result<PlaybackData> = runCatching {
        Timber.tag(logTag).d("Fetching player response for videoId: $videoId, playlistId: $playlistId")
        PlaybackLogManager.log(PlaybackLogLevel.INFO, "Resolving playback data", "Video: $videoId")

        val isLoggedIn = YouTube.cookie != null

        var signatureTimestamp: Int? = null
        var signatureTimestampFetched = false
        suspend fun getSigTimestampLazy(): Int? {
            if (!signatureTimestampFetched) {
                val result = getSignatureTimestampOrNull(videoId)
                signatureTimestamp = result.timestamp
                signatureTimestampFetched = true
            }
            return signatureTimestamp
        }

        var poToken: PoTokenResult? = null
        val sessionId = if (isLoggedIn) YouTube.dataSyncId else YouTube.visitorData
        if (MAIN_CLIENT.useWebPoTokens && sessionId != null) {
            try {
                poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
            } catch (e: Exception) {
                Timber.tag(logTag).e(e, "PoToken generation failed: ${e.message}")
            }
        }

        // Fast path: do NOT block stream resolution waiting on WEB_REMIX + WebView PoToken metadata
        val mainSigTimestamp = if (MAIN_CLIENT.useSignatureTimestamp) getSigTimestampLazy() else null
        var mainPlayerResponse = YouTube.player(
            videoId,
            playlistId,
            MAIN_CLIENT,
            mainSigTimestamp,
            poToken?.playerRequestPoToken
        ).getOrThrow()

        var usedAgeRestrictedClient: YouTubeClient? = null
        val mainStatus = mainPlayerResponse.playabilityStatus.status
        val isAgeRestrictedFromResponse = mainStatus in listOf(
            "AGE_CHECK_REQUIRED",
            "AGE_VERIFICATION_REQUIRED",
            "CONTENT_CHECK_REQUIRED"
        )
        val wasOriginallyAgeRestricted = isAgeRestrictedFromResponse

        if (isAgeRestrictedFromResponse && isLoggedIn) {
            val creatorResponse = YouTube.player(videoId, playlistId, WEB_CREATOR, null, null).getOrNull()
            if (creatorResponse?.playabilityStatus?.status == "OK") {
                mainPlayerResponse = creatorResponse
                usedAgeRestrictedClient = WEB_CREATOR
            }
        }

        val audioConfig = mainPlayerResponse.playerConfig?.audioConfig
        val videoDetails = mainPlayerResponse.videoDetails
        val playbackTracking = mainPlayerResponse.playbackTracking
        var format: PlayerResponse.StreamingData.Format? = null
        var streamUrl: String? = null
        var streamExpiresInSeconds: Int? = null
        var streamPlayerResponse: PlayerResponse? = null
        val retryMainPlayerResponse: PlayerResponse? = if (usedAgeRestrictedClient != null) mainPlayerResponse else null

        val currentStatus = mainPlayerResponse.playabilityStatus.status
        val isAgeRestricted = currentStatus in listOf(
            "AGE_CHECK_REQUIRED",
            "AGE_VERIFICATION_REQUIRED",
            "CONTENT_CHECK_REQUIRED"
        )

        val isPrivateTrack = mainPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"
        val musicVideoType = mainPlayerResponse.videoDetails?.musicVideoType.orEmpty()
        val effectiveHints = contentHints.copy(
            isExplicit = contentHints.isExplicit == true || isAgeRestricted,
            isKidsContent = contentHints.isKidsContent
                ?: musicVideoType.contains("KIDS", ignoreCase = true).takeIf { it },
            isLive = contentHints.isLive
                ?: musicVideoType.contains("LIVE", ignoreCase = true).takeIf { it },
            isUploaded = isPrivateTrack,
        )
        val baseClients = listOf(
            MAIN_CLIENT,
            YouTubeClient.ANDROID_VR_1_65_10,
            YouTubeClient.VISIONOS,
            YouTubeClient.IPADOS,
        )
        val nowMs = System.currentTimeMillis()
        val rawOrdered = (baseClients + fallbackStrategy.resolveClients(effectiveHints))
            .distinctBy { clientKey(it) }
        val promoted = preferredClientKey?.let { pref ->
            val match = rawOrdered.firstOrNull { clientKey(it) == pref }
            if (match != null) listOf(match) + rawOrdered.filter { clientKey(it) != pref } else rawOrdered
        } ?: rawOrdered

        val streamClients = promoted.filter { c ->
            !isClientExcludedForTrack(videoId, c, nowMs) &&
                (clientCooldownUntilMs[clientKey(c)] ?: 0L) <= nowMs
        }.ifEmpty {
            // If all clients are temporarily cooled down, retry non-excluded clients ordered by oldest cooldown
            promoted.filter { !isClientExcludedForTrack(videoId, it, nowMs) }
                .ifEmpty { promoted }
                .sortedBy { clientCooldownUntilMs[clientKey(it)] ?: 0L }
        }
        val trackFailedUrls = failedStreamUrls[videoId].orEmpty()
        var successClient: YouTubeClient? = null
        var fallbackCandidate: Triple<YouTubeClient, PlayerResponse.StreamingData.Format, Pair<String, Int>>? = null

        for ((clientIndex, client) in streamClients.withIndex()) {
            format = null
            streamUrl = null
            streamExpiresInSeconds = null

            if (client.loginRequired && !isLoggedIn && YouTube.cookie == null) {
                continue
            }
            if (client.requirePoToken && poToken == null) {
                continue
            }

            if (client == MAIN_CLIENT && !isClientExcludedForTrack(videoId, MAIN_CLIENT, nowMs)) {
                streamPlayerResponse = retryMainPlayerResponse ?: mainPlayerResponse
            } else {
                if (client.useWebPoTokens && poToken == null && sessionId != null) {
                    try {
                        poToken = poTokenGenerator.getWebClientPoToken(videoId, sessionId)
                    } catch (_: Exception) { }
                }

                val clientPoToken = if (client.useWebPoTokens) poToken?.playerRequestPoToken else null
                val clientSigTimestamp = if (wasOriginallyAgeRestricted || !client.useSignatureTimestamp) null else getSigTimestampLazy()
                streamPlayerResponse =
                    YouTube.player(videoId, playlistId, client, clientSigTimestamp, clientPoToken).getOrNull()
            }

            if (streamPlayerResponse?.playabilityStatus?.status == "OK") {
                val responseToUse = streamPlayerResponse

                format = findFormat(responseToUse, audioQuality, connectivityManager)
                if (format == null) continue

                streamUrl = findUrlOrNull(format, videoId, responseToUse, skipNewPipe = wasOriginallyAgeRestricted)
                if (streamUrl == null) continue

                val currentClient = client

                if (streamUrl.contains("n=")) {
                    try {
                        var transformed = EjsNTransformSolver.transformNParamInUrl(streamUrl)
                        if (transformed == streamUrl) {
                            transformed = CipherDeobfuscator.transformNParamInUrl(streamUrl)
                        }
                        if (transformed == streamUrl) {
                            transformed = com.music.innertube.pages.YouTubeExtractor.deobfuscateUrlNParam(streamUrl)
                        }
                        if (transformed != streamUrl) {
                            streamUrl = transformed
                        }
                    } catch (e: Exception) {
                        Timber.tag(logTag).w(e, "N-transform failed")
                    }
                }

                if (currentClient.useWebPoTokens && poToken?.streamingDataPoToken != null) {
                    val separator = if ("?" in streamUrl!!) "&" else "?"
                    streamUrl = "${streamUrl}${separator}pot=${poToken.streamingDataPoToken}"
                }

                if (streamUrl in trackFailedUrls) {
                    excludeClientForTrack(videoId, currentClient.clientName)
                    continue
                }

                streamExpiresInSeconds = streamPlayerResponse.streamingData?.expiresInSeconds
                if (streamExpiresInSeconds == null) continue

                val isPrivatelyOwned = streamPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"

                if (isPrivatelyOwned) {
                    successClient = currentClient
                    break
                }

                val verdict = StreamHealthProber.probe(streamUrl!!, currentClient.streamHeaders())
                if (verdict == StreamHealthProber.Verdict.OK) {
                    preferredClientKey = clientKey(currentClient)
                    clientCooldownUntilMs.remove(clientKey(currentClient))
                    successClient = currentClient
                    break
                } else {
                    if (verdict == StreamHealthProber.Verdict.UNREACHABLE && fallbackCandidate == null) {
                        fallbackCandidate = Triple(currentClient, format, streamUrl!! to streamExpiresInSeconds)
                    }
                    if (currentClient.useWebPoTokens) {
                        var nTransformWorked = false
                        try {
                            val nTransformed = CipherDeobfuscator.transformNParamInUrl(streamUrl!!)
                            if (nTransformed != streamUrl &&
                                StreamHealthProber.probe(nTransformed, currentClient.streamHeaders()) == StreamHealthProber.Verdict.OK
                            ) {
                                streamUrl = nTransformed
                                nTransformWorked = true
                                preferredClientKey = clientKey(currentClient)
                                clientCooldownUntilMs.remove(clientKey(currentClient))
                                successClient = currentClient
                            }
                        } catch (_: Exception) { }

                        if (nTransformWorked) break
                    }
                    clientCooldownUntilMs[clientKey(currentClient)] = System.currentTimeMillis() + CLIENT_FAILURE_COOLDOWN_MS
                    excludeClientForTrack(videoId, clientKey(currentClient))
                    if (clientIndex == streamClients.size - 1 && fallbackCandidate != null) {
                        successClient = fallbackCandidate.first
                        format = fallbackCandidate.second
                        streamUrl = fallbackCandidate.third.first
                        streamExpiresInSeconds = fallbackCandidate.third.second
                        break
                    }
                }
            } else {
                clientCooldownUntilMs[clientKey(client)] = System.currentTimeMillis() + CLIENT_FAILURE_COOLDOWN_MS
            }
        }

        if (successClient == null && fallbackCandidate != null) {
            successClient = fallbackCandidate.first
            format = fallbackCandidate.second
            streamUrl = fallbackCandidate.third.first
            streamExpiresInSeconds = fallbackCandidate.third.second
        }

        if (successClient == null || format == null || streamUrl == null || streamExpiresInSeconds == null) {
            throw Exception("Bad stream player response or non-playable format")
        }

        lastClientUsedForTrack[videoId] = successClient.clientName

        PlaybackData(
            audioConfig = audioConfig,
            videoDetails = videoDetails,
            playbackTracking = playbackTracking,
            format = format!!,
            streamUrl = streamUrl!!,
            streamExpiresInSeconds = streamExpiresInSeconds!!,
            streamClient = successClient.clientName,
            streamHeaders = successClient.streamHeaders(),
        )
    }

    private fun YouTubeClient.streamHeaders(): Map<String, String> =
        buildMap {
            put("User-Agent", userAgent)
            put("Accept", "*/*")
            put("Accept-Language", "en-US,en;q=0.9")

            when (clientName) {
                "WEB_REMIX" -> {
                    put("Referer", "https://music.youtube.com/")
                    put("Origin", "https://music.youtube.com")
                }
                "WEB_CREATOR" -> {
                    put("Referer", "https://studio.youtube.com/")
                    put("Origin", "https://studio.youtube.com")
                }
                else -> {
                    put("Referer", "https://www.youtube.com/")
                    put("Origin", "https://www.youtube.com")
                }
            }
        }

    suspend fun playerResponseForMetadata(
        videoId: String,
        playlistId: String? = null,
    ): Result<PlayerResponse> {
        return YouTube.player(videoId, playlistId, client = WEB_REMIX)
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

    data class SignatureTimestampResult(
        val timestamp: Int?,
        val isAgeRestricted: Boolean
    )

    private fun getSignatureTimestampOrNull(videoId: String): SignatureTimestampResult {
        val result = NewPipeExtractor.getSignatureTimestamp(videoId)
        return result.fold(
            onSuccess = { timestamp ->
                SignatureTimestampResult(timestamp, isAgeRestricted = false)
            },
            onFailure = { error ->
                val isAgeRestricted = error.message?.contains("age-restricted", ignoreCase = true) == true ||
                    error.cause?.message?.contains("age-restricted", ignoreCase = true) == true
                SignatureTimestampResult(null, isAgeRestricted)
            }
        )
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

        val deobfuscatedUrl = NewPipeExtractor.getStreamUrl(format, videoId)
        if (deobfuscatedUrl != null) return deobfuscatedUrl

        val streamUrls = YouTube.getNewPipeStreamUrls(videoId)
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
        lastClientUsedForTrack.remove(cleanId)?.let { lastClient ->
            excludeClientForTrack(cleanId, lastClient)
        }
        Timber.tag(logTag).d("Force refreshed & excluded failed client for videoId=$cleanId")
    }
}
