// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import android.util.Log
import android.util.LruCache
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.vibevault.app.domain.model.Track
import com.vibevault.app.network.StreamNetwork
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.roundToInt

@EntryPoint
@InstallIn(SingletonComponent::class)
interface MotionArtworkEntryPoint {
    @OptIn(UnstableApi::class)
    fun mediaCache(): Cache
}

/**
 * Silent, endlessly looping cover video or Canvas. Stays transparent until its first frame, and turns
 * transparent again on any error, so the still cover underneath is always the fallback.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun MotionArtworkPlayer(
    url: String,
    playing: Boolean,
    modifier: Modifier = Modifier,
    onVisibleChange: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var visible by remember(url) { mutableStateOf(false) }
    var aspectRatio by remember(url) { mutableFloatStateOf(1f) }
    val latestOnVisibleChange by rememberUpdatedState(onVisibleChange)
    val fadeIn by animateFloatAsState(if (visible) 1f else 0f, tween(350), label = "motionArtworkAlpha")

    val player = remember(url) {
        // Cached, because ExoPlayer would otherwise download the whole clip again on every loop.
        val dataSource = CacheDataSource.Factory()
            .setCache(
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    MotionArtworkEntryPoint::class.java
                ).mediaCache()
            )
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(StreamNetwork.sharedClient))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSource))
            .build()
            .apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setMaxVideoSize(1080, 1080)
                    .build()
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() {
                        visible = true
                        latestOnVisibleChange(true)
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            aspectRatio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        visible = false
                        latestOnVisibleChange(false)
                    }
                })
                try {
                    setMediaItem(MediaItem.fromUri(url))
                    prepare()
                } catch (e: Exception) {
                    Log.w("MotionArtwork", "Animated cover unavailable", e)
                }
            }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LifecycleStartEffect(player, playing) {
        player.playWhenReady = playing
        onStopOrDispose { player.playWhenReady = false }
    }

    AndroidView(
        factory = { TextureView(it).apply { isOpaque = false } },
        update = { player.setVideoTextureView(it) },
        modifier = modifier
            .layout { measurable, constraints ->
                val width = constraints.maxWidth
                val height = constraints.maxHeight
                val coverHeight = max(height.toFloat(), width / aspectRatio)
                val placeable = measurable.measure(
                    Constraints.fixed((coverHeight * aspectRatio).roundToInt(), coverHeight.roundToInt())
                )
                layout(width, height) {
                    placeable.place((width - placeable.width) / 2, (height - placeable.height) / 2)
                }
            }
            .graphicsLayer { alpha = fadeIn }
    )
}

/** Finds the looping cover video of a track's album from Apple's public catalogue pages. */
internal object MotionArtworkResolver {

    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

    private val CONTAINERS = listOf("videoArtwork", "tallVideoArtwork", "editorialVideo")
    private val CLIPS = listOf("motionDetailSquare", "motionAlbumSquare1x1", "motionSquare", "motionDetailTall")
    private val ARTIST_SEPARATOR = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+|\\s*[,&/;]\\s*", RegexOption.IGNORE_CASE)
    private val CHANNEL_SUFFIX = Regex("(?:\\s+-\\s+Topic|\\s*VEVO)$", RegexOption.IGNORE_CASE)

    private val client by lazy {
        StreamNetwork.sharedClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    /** Video URL per song; empty for a song known to have none. Failed lookups are not stored. */
    private val cache = LruCache<String, String>(64)

    suspend fun resolve(track: Track): String? {
        val artist = primaryArtist(track.artist)
        if (track.isVideo || normalize(artist).isEmpty() || normalize(track.title).isEmpty()) return null
        val key = "${normalize(artist)}|${normalize(track.title)}|${normalize(track.album)}"
        cache.get(key)?.let { return it.ifEmpty { null } }
        // Skipping quickly through a queue must not send one search per skipped track.
        delay(500)
        val found = runInterruptible(Dispatchers.IO) {
            try {
                lookup(artist, track.title, track.album)
            } catch (_: Exception) {
                null
            }
        } ?: return null
        cache.put(key, found)
        return found.ifEmpty { null }
    }

    private fun lookup(artist: String, title: String, album: String): String? {
        val term = URLEncoder.encode("$artist $title", "UTF-8")
        val search = get("https://itunes.apple.com/search?term=$term&entity=song&limit=10") ?: return null
        val page = albumPageUrl(search, artist, title, album) ?: return ""
        return findMotionVideo(get(page) ?: return null).orEmpty()
    }

    private fun get(url: String): String? =
        client.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
            .execute()
            .use { if (it.isSuccessful) it.body?.string() else null }

    fun primaryArtist(artist: String): String =
        artist.split(ARTIST_SEPARATOR, limit = 2).first().replace(CHANNEL_SUFFIX, "").trim()

    /** The album page of the search hit for this very song, preferring the album being played. */
    fun albumPageUrl(searchJson: String, artist: String, title: String, album: String): String? {
        val results = (Json.parseToJsonElement(searchJson) as? JsonObject)?.get("results") as? JsonArray ?: return null
        val matches = results.filterIsInstance<JsonObject>().filter {
            overlaps(it.text("artistName"), artist) && overlaps(it.text("trackName"), title)
        }
        val best = matches.firstOrNull { normalize(it.text("collectionName")) == normalize(album) } ?: matches.firstOrNull()
        return best?.text("collectionViewUrl")?.substringBefore('?')?.takeIf { it.startsWith("https://music.apple.com/") }
    }

    fun findMotionVideo(html: String): String? {
        val marker = html.indexOf("id=\"serialized-server-data\"")
        if (marker < 0) return null
        val start = html.indexOf('>', marker) + 1
        val end = html.indexOf("</script>", start)
        if (start == 0 || end < 0) return null
        return findVideo(Json.parseToJsonElement(html.substring(start, end)))
    }

    private fun findVideo(node: JsonElement): String? = when (node) {
        is JsonObject -> CONTAINERS.firstNotNullOfOrNull { name ->
            (node[name] as? JsonObject)?.let { container ->
                val clips = container["dictionary"] as? JsonObject ?: container
                CLIPS.firstNotNullOfOrNull { clip ->
                    (clips[clip] as? JsonObject)?.text("video")?.takeIf { it.startsWith("https://") }
                }
            }
        } ?: node.values.firstNotNullOfOrNull(::findVideo)
        is JsonArray -> node.firstNotNullOfOrNull(::findVideo)
        else -> null
    }

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun overlaps(a: String, b: String): Boolean {
        val x = normalize(a)
        val y = normalize(b)
        return x.isNotEmpty() && y.isNotEmpty() && (x in y || y in x)
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }
}
