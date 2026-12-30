// Adapted from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0.
package com.vibevault.app.ui.screens.player

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith

/**
 * Identity of one cover image with the provider's size segment removed, so a resolution upgrade of
 * the same cover never reloads it or replays a track transition.
 */
@JvmInline
internal value class ArtworkKey private constructor(val value: String) {
    companion object {
        private val YT_VIDEO_ID = Regex("^https?://[^/]*ytimg\\.com/(?:vi|vi_webp)/([^/?#]+)", RegexOption.IGNORE_CASE)
        private val GOOGLE_HOST = Regex("^https?://[^/]*(?:googleusercontent|ggpht)\\.com/", RegexOption.IGNORE_CASE)
        private val APPLE_SIZE_FILE = Regex("(^https?://[^/]*mzstatic\\.com/.*)/\\d+x\\d+(?:bb|cc)?\\.\\w+$", RegexOption.IGNORE_CASE)
        private val SAAVN_SIZE = Regex("(^https?://[^/]*saavncdn\\.com/.*)-\\d+x\\d+(\\.\\w+)$", RegexOption.IGNORE_CASE)

        // i.scdn.co image ids share the album hash; only the 16-character size prefix differs.
        private val SPOTIFY_IMAGE = Regex("^https?://i\\.scdn\\.co/image/ab67616d[0-9a-f]{8}([0-9a-f]+)", RegexOption.IGNORE_CASE)

        fun parse(url: String?): ArtworkKey? {
            val raw = url?.trim().orEmpty()
            if (raw.isEmpty()) return null
            YT_VIDEO_ID.find(raw)?.let { return ArtworkKey("ytimg:${it.groupValues[1]}") }
            SPOTIFY_IMAGE.find(raw)?.let { return ArtworkKey("scdn:${it.groupValues[1]}") }
            return ArtworkKey(
                when {
                    GOOGLE_HOST.containsMatchIn(raw) -> raw.substringBefore('=')
                    APPLE_SIZE_FILE.containsMatchIn(raw) -> APPLE_SIZE_FILE.replace(raw, "$1")
                    SAAVN_SIZE.containsMatchIn(raw) -> SAAVN_SIZE.replace(raw, "$1$2")
                    else -> raw
                }
            )
        }
    }
}

/**
 * -1 when the queue moved backwards to reach [currentIndex], 1 otherwise. Works from the outgoing
 * track's position instead of its old index, which a shuffle or reorder makes stale.
 */
internal fun trackChangeDirection(queueIds: List<String>, previousId: String, currentIndex: Int): Int {
    val previousIndex = queueIds.indexOf(previousId)
    val last = queueIds.lastIndex
    return when {
        previousIndex < 0 -> 1
        last > 1 && previousIndex == last && currentIndex == 0 -> 1
        last > 1 && previousIndex == 0 && currentIndex == last -> -1
        currentIndex < previousIndex -> -1
        else -> 1
    }
}

/** Classic Fade & Slide: a short directional slide with a crossfade and a slight scale. */
internal fun classicArtworkTransition(direction: Int): ContentTransform {
    val slide: (Int) -> Int = { width -> (width * 0.26f).toInt() * direction }
    return (
        slideInHorizontally(tween(280, easing = FastOutSlowInEasing), initialOffsetX = slide) +
            fadeIn(tween(260, easing = FastOutSlowInEasing)) +
            scaleIn(tween(280, easing = FastOutSlowInEasing), initialScale = 0.95f)
        ).togetherWith(
        slideOutHorizontally(tween(260, easing = FastOutSlowInEasing), targetOffsetX = { -slide(it) }) +
            fadeOut(tween(220, easing = FastOutSlowInEasing)) +
            scaleOut(tween(260, easing = FastOutSlowInEasing), targetScale = 0.95f)
    )
}
