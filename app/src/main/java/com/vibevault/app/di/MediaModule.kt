package com.vibevault.app.di

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.vibevault.app.data.youtube.StreamHealthProber
import com.vibevault.app.data.youtube.YTPlayerUtils
import com.vibevault.app.network.StreamNetwork
import com.vibevault.app.player.media.ChunkedDataSource
import com.vibevault.app.player.media.httpResponseCodeOf
import com.vibevault.app.player.media.StreamSourceChangedException
import com.vibevault.app.player.media.shouldSkipPassthroughFallback
import com.vibevault.app.player.media.streamCacheKey
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * MediaModule — ExoPlayer, AudioAttributes, LoadControl, and MediaSession.
 *
 * ExoPlayer is configured for low-latency streaming (modeled after Obsidian-Music):
 *   - 1s initial playback buffer, 15s min, 50s max, 8MB target bytes.
 *   - Bounded-range ChunkedDataSource + pooled StreamNetwork/StreamDns to bypass CDN pacing.
 *   - Audio-only renderers + 750ms-1500ms AudioTrack buffer to prevent DSP underruns.
 */
@Module
@InstallIn(SingletonComponent::class)
object MediaModule {

    @Provides
    @Singleton
    fun provideAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun provideLoadControl(): LoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            15_000, // minBufferMs
            50_000, // maxBufferMs
            1_000,  // bufferForPlaybackMs (fast start)
            2_000   // bufferForPlaybackAfterRebufferMs
        )
        .setTargetBufferBytes(8 * 1024 * 1024)
        .setBackBuffer(10_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun provideCache(
        @ApplicationContext context: Context
    ): androidx.media3.datasource.cache.Cache {
        val cacheDir = java.io.File(context.cacheDir, "media_cache")
        // 500 MB cache size
        val cacheEvictor = androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(500 * 1024 * 1024)
        val databaseProvider = androidx.media3.database.StandaloneDatabaseProvider(context)
        return androidx.media3.datasource.cache.SimpleCache(cacheDir, cacheEvictor, databaseProvider)
    }

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun provideMediaSourceFactory(
        @ApplicationContext context: Context,
        cache: androidx.media3.datasource.cache.Cache,
        streamResolver: com.vibevault.app.player.media.StreamResolver
    ): MediaSource.Factory {
        val okHttpDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            StreamNetwork.sharedClient
        )

        val chunkedDataSourceFactory = ChunkedDataSource.Factory(
            upstream = okHttpDataSourceFactory,
            chunkBytesProvider = { 512L * 1024L },
            maxRangeBytesProvider = { url -> StreamHealthProber.maxRangeBytesForStreamUrl(url) },
            onStreamRefused = { url, statusCode ->
                YTPlayerUtils.onStreamHttpRefused(url, statusCode)
                streamResolver.onStreamRefused(url)
            }
        )

        val resolvingFactory = androidx.media3.datasource.ResolvingDataSource.Factory(
            chunkedDataSourceFactory,
            streamResolver::resolveForPlayback
        )

        val cacheDataSourceFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(resolvingFactory)
            .setCacheKeyFactory { dataSpec ->
                val id = dataSpec.key
                    ?: dataSpec.uri.takeIf { it.scheme == "vibevault" }?.getQueryParameter("id")?.takeIf { it.isNotBlank() }
                id?.let(::streamCacheKey) ?: dataSpec.uri.toString()
            }
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

        val extractorsFactory = androidx.media3.extractor.ExtractorsFactory {
            arrayOf(
                androidx.media3.extractor.mkv.MatroskaExtractor(),        // .webm / Opus
                androidx.media3.extractor.mp4.FragmentedMp4Extractor(),   // fragmented .mp4 / AAC (YouTube)
                androidx.media3.extractor.mp4.Mp4Extractor(),             // regular .mp4 / AAC (JioSaavn)
                androidx.media3.extractor.flac.FlacExtractor(),           // the rest: what add-ons serve
                androidx.media3.extractor.ogg.OggExtractor(),
                androidx.media3.extractor.wav.WavExtractor(),
                androidx.media3.extractor.ts.AdtsExtractor(),
                androidx.media3.extractor.mp3.Mp3Extractor()
            )
        }

        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            cacheDataSourceFactory,
            extractorsFactory
        ).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                if (loadErrorInfo.exception is StreamSourceChangedException ||
                    shouldSkipPassthroughFallback(httpResponseCodeOf(loadErrorInfo.exception)) ||
                    loadErrorInfo.errorCount > 1
                ) {
                    return C.TIME_UNSET
                }
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        })
    }

    @OptIn(UnstableApi::class)
    @Provides
    @Singleton
    fun provideExoPlayer(
        @ApplicationContext context: Context,
        audioAttributes: AudioAttributes,
        loadControl: LoadControl,
        mediaSourceFactory: MediaSource.Factory
    ): ExoPlayer {
        val renderersFactory = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
            init {
                setEnableDecoderFallback(true)
                forceDisableMediaCodecAsynchronousQueueing()
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioTrackBufferSizeProvider(
                        DefaultAudioTrackBufferSizeProvider.Builder()
                            .setMinPcmBufferDurationUs(750_000)
                            .setMaxPcmBufferDurationUs(1_500_000)
                            .setPcmBufferMultiplicationFactor(4)
                            .build()
                    )
                    .setAudioProcessorChain(
                        androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain(
                            com.vibevault.app.player.audio.AudioEffectManager.createAudioProcessor()
                        )
                    )
                    .build()
            }

            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // Audio-only player: skip hardware video decoder initialization overhead
            }
        }

        val trackSelector = DefaultTrackSelector(context).apply {
            parameters = buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(mediaSourceFactory)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setHandleAudioBecomingNoisy(true)   // Pause on headphone disconnect
            .build()
    }

}
