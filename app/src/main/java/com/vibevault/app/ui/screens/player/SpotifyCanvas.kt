// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.ui.screens.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import com.vibevault.app.domain.model.Track
import kotlinx.coroutines.delay

/** Keeps the white controls and titles readable over any clip. */
private val CanvasShade = Brush.verticalGradient(
    listOf(
        Color.Black.copy(alpha = 0.45f),
        Color.Black.copy(alpha = 0.05f),
        Color.Black.copy(alpha = 0.35f),
        Color.Black.copy(alpha = 0.80f),
    )
)

/** The Canvas of [track]: null while it is being looked up, empty when there is none or it is not [enabled]. */
@Composable
internal fun rememberCanvasUrl(track: Track, enabled: Boolean, lookup: suspend (Track) -> String?): String? {
    var url by remember(track.id, enabled) { mutableStateOf(if (enabled) null else "") }
    LaunchedEffect(track.id, enabled) {
        if (!enabled) return@LaunchedEffect
        // Skipping quickly through a queue must not send one request per skipped track.
        delay(300)
        url = lookup(track).orEmpty()
    }
    return url
}

/** The looping video behind the whole player. An outgoing clip stands still while it fades, so only the current one plays. */
@Composable
internal fun SpotifyCanvas(
    url: String?,
    playing: Boolean,
    shade: () -> Float,
    onVisibleChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().clipToBounds()) {
        Crossfade(targetState = url.orEmpty(), animationSpec = tween(220), label = "spotifyCanvas") { clip ->
            if (clip.isNotEmpty()) {
                MotionArtworkPlayer(
                    url = clip,
                    playing = playing && clip == url,
                    modifier = Modifier.fillMaxSize(),
                    onVisibleChange = { visible -> if (clip == url) onVisibleChange(visible) },
                )
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = shade() }.background(CanvasShade))
    }
}
