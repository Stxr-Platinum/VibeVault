package com.vibevault.app.domain.resolver

import android.content.Context
import com.music.jiosaavn.SaavnService
import com.music.jiosaavn.cache.SaavnCache
import com.music.jiosaavn.matcher.SaavnMatcher
import com.music.jiosaavn.models.SaavnSong
import com.vibevault.app.constants.EnableSaavnStreamingKey
import com.vibevault.app.constants.SaavnAudioQuality
import com.vibevault.app.constants.SaavnAudioQualityKey
import com.vibevault.app.data.youtube.YTPlayerUtils
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.get
import com.vibevault.app.utils.getAsync
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tier 3 Secondary Provider Intercept — JioSaavn.
 * Uses SaavnCache + SaavnMatcher for fast resolution without blocking CDN pings.
 */
@Singleton
class JioSaavnStreamResolver @Inject constructor(
    @ApplicationContext private val context: Context
) : StreamResolverTier {

    override val tierName: String = "JioSaavn Intercept (Tier 3)"
    override val priority: Int = 1

    override val isEnabled: Boolean
        get() = context.dataStore.get(EnableSaavnStreamingKey, true)

    override suspend fun resolve(spec: TrackResolutionSpec): YTPlayerUtils.PlaybackData? {
        if (!context.dataStore.getAsync(EnableSaavnStreamingKey, true)) {
            return null
        }

        val title = spec.title
        val artist = if (spec.artist.equals("Unknown", ignoreCase = true) || spec.artist.equals("Unknown Artist", ignoreCase = true)) "" else spec.artist
        if (title.isBlank() || com.vibevault.app.utils.TrackMatcher.hasVersionModifier(title)) {
            return null
        }

        val cacheKey = spec.videoId?.takeIf { it.isNotBlank() } ?: "$title::$artist"
        var bestSong: SaavnSong? = SaavnCache.getMatchedSong(cacheKey)

        if (bestSong == null) {
            val target = SaavnMatcher.Target(
                title = title,
                artist = artist,
                durationSec = spec.durationSeconds,
                album = null,
                isVideo = false,
            )
            for (query in SaavnMatcher.queries(target)) {
                val rawSongs = SaavnService.searchSongs(query).getOrNull()
                if (!rawSongs.isNullOrEmpty()) {
                    val matched = SaavnMatcher.best(rawSongs, target)
                    if (matched != null) {
                        bestSong = matched
                        SaavnCache.putMatchedSong(cacheKey, matched)
                        break
                    }
                }
            }
        }

        if (bestSong == null) return null

        val qualityKey = context.dataStore.getAsync(SaavnAudioQualityKey, SaavnAudioQuality.QUALITY_320.name)
        val quality = runCatching { SaavnAudioQuality.valueOf(qualityKey) }
            .getOrDefault(SaavnAudioQuality.QUALITY_320)

        var streamUrl = SaavnCache.getStreamUrl(bestSong.id, quality.toApiValue())
        if (streamUrl.isNullOrBlank()) {
            streamUrl = SaavnService.selectBestUrl(bestSong.downloadUrl, quality.toApiValue())
            if (streamUrl.isNullOrBlank()) {
                streamUrl = SaavnService.getBestStreamUrl(bestSong.id, quality.toApiValue())
            }
            if (!streamUrl.isNullOrBlank()) {
                SaavnCache.putStreamUrl(bestSong.id, quality.toApiValue(), streamUrl)
            }
        }

        if (streamUrl.isNullOrBlank()) return null

        val bitrateBps = when (quality) {
            SaavnAudioQuality.QUALITY_320 -> 320_000
            SaavnAudioQuality.QUALITY_160 -> 160_000
            SaavnAudioQuality.QUALITY_96 -> 96_000
        }
        val durSec = spec.durationSeconds ?: bestSong.duration
        val contentLength = durSec?.let { it.toLong() * (bitrateBps / 8L) }

        Timber.tag("JioSaavnStreamResolver").i("Resolved JioSaavn stream: $streamUrl (quality=${quality.toApiValue()})")

        return YTPlayerUtils.PlaybackData(
            audioConfig = null,
            videoDetails = null,
            playbackTracking = null,
            format = com.music.innertube.models.response.PlayerResponse.StreamingData.Format(
                itag = when (quality) {
                    SaavnAudioQuality.QUALITY_320 -> 141
                    SaavnAudioQuality.QUALITY_160 -> 140
                    SaavnAudioQuality.QUALITY_96 -> 139
                },
                url = streamUrl,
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
            streamUrl = streamUrl,
            streamExpiresInSeconds = 3600,
            streamClient = "JioSaavn",
            isSaavnStream = true
        )
    }
}
