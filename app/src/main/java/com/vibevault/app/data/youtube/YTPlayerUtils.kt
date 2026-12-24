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
import okhttp3.Dns
import okhttp3.OkHttpClient
import timber.log.Timber
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

object YTPlayerUtils {
    private const val logTag = "YTPlayerUtils"
    private const val TAG = "YTPlayerUtils"

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                return when (YouTube.ipVersion) {
                    IpVersion.IPV4 -> addresses.filter { it is Inet4Address }.ifEmpty { addresses }
                    IpVersion.IPV6 -> addresses.filter { it is Inet6Address }.ifEmpty { addresses }
                    IpVersion.AUTO -> {
                        val ipv4 = addresses.filterIsInstance<Inet4Address>()
                        val ipv6 = addresses.filterIsInstance<Inet6Address>()
                        ipv4 + ipv6
                    }
                }
            }
        })
        .proxySelector(object : ProxySelector() {
            override fun select(uri: URI?): List<Proxy> = listOfNotNull(YouTube.proxy ?: Proxy.NO_PROXY)
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
                Timber.tag(TAG).e(ioe, "Proxy connection failed for URI: $uri")
            }
        })
        .proxyAuthenticator { _, response ->
            YouTube.proxyAuth?.let { auth ->
                response.request.newBuilder()
                    .header("Proxy-Authorization", auth)
                    .build()
            } ?: response.request
        }
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val poTokenGenerator = PoTokenGenerator()

    private val MAIN_CLIENT: YouTubeClient = ANDROID_VR_1_43_32
    private val fallbackStrategy = ContentAwareFallbackStrategy()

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
                Timber.tag(logTag).d("JioSaavn streaming enabled — trying Saavn for videoId=$videoId")
                val saavnResult = resolveSaavnFast(
                    videoId = videoId,
                    playlistId = playlistId,
                    context = context,
                    hintTitle = hintTitle,
                    hintArtist = hintArtist,
                    hintDurationSec = hintDurationSec,
                )
                if (saavnResult != null) {
                    return Result.success(saavnResult)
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
        val resolvedFallback = fallbackStrategy.resolveClients(effectiveHints)
        val streamClients = if (MAIN_CLIENT in resolvedFallback) {
            listOf(MAIN_CLIENT) + (resolvedFallback - MAIN_CLIENT)
        } else {
            listOf(MAIN_CLIENT) + resolvedFallback
        }
        var successClient: YouTubeClient? = null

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

            if (client == MAIN_CLIENT) {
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

                streamExpiresInSeconds = streamPlayerResponse.streamingData?.expiresInSeconds
                if (streamExpiresInSeconds == null) continue

                val isPrivatelyOwned = streamPlayerResponse.videoDetails?.musicVideoType == "MUSIC_VIDEO_TYPE_PRIVATELY_OWNED_TRACK"

                if (client == MAIN_CLIENT || isPrivatelyOwned || clientIndex == streamClients.size - 1) {
                    successClient = currentClient
                    break
                }

                if (validateStatus(streamUrl!!, currentClient.streamHeaders())) {
                    successClient = currentClient
                    break
                } else {
                    if (currentClient.useWebPoTokens) {
                        var nTransformWorked = false
                        try {
                            val nTransformed = CipherDeobfuscator.transformNParamInUrl(streamUrl!!)
                            if (nTransformed != streamUrl) {
                                if (validateStatus(nTransformed, currentClient.streamHeaders())) {
                                    streamUrl = nTransformed
                                    nTransformWorked = true
                                    successClient = currentClient
                                }
                            }
                        } catch (_: Exception) { }

                        if (nTransformWorked) break
                    }
                }
            }
        }

        if (streamPlayerResponse == null || streamPlayerResponse.playabilityStatus.status != "OK" || format == null || streamUrl == null || streamExpiresInSeconds == null) {
            throw Exception("Bad stream player response or non-playable format")
        }

        PlaybackData(
            audioConfig = audioConfig,
            videoDetails = videoDetails,
            playbackTracking = playbackTracking,
            format = format!!,
            streamUrl = streamUrl!!,
            streamExpiresInSeconds = streamExpiresInSeconds!!,
            streamClient = successClient?.clientName ?: "unknown",
            streamHeaders = successClient?.streamHeaders().orEmpty(),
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

    private fun validateStatus(
        url: String,
        requestHeaders: Map<String, String>,
    ): Boolean {
        try {
            val requestBuilder = okhttp3.Request.Builder()
                .head()
                .url(url)

            requestHeaders.forEach { (name, value) ->
                requestBuilder.header(name, value)
            }

            YouTube.cookie?.let { cookie ->
                requestBuilder.addHeader("Cookie", cookie)
            }

            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                return response.isSuccessful
            }
        } catch (e: Exception) {
            reportException(e)
        }
        return false
    }

    private fun reportException(e: Exception) {
        Timber.tag(logTag).w(e, "Exception reported in YTPlayerUtils")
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
        Timber.tag(logTag).d("Force refreshing for videoId: $videoId")
    }
}
