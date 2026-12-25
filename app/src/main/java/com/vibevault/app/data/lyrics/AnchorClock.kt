package com.vibevault.app.data.lyrics

/**
 * Single authoritative speed-aware extrapolation clock for all lyrics views.
 */
open class AnchorClock(private val timeSource: () -> Long = System::nanoTime) {

    private data class Anchor(
        val positionMs: Long,
        val atNanos: Long,
        val speed: Float,
        val playing: Boolean
    )

    @Volatile
    private var anchor: Anchor = Anchor(0L, timeSource(), 1.0f, false)

    val isPlaying: Boolean get() = anchor.playing
    val anchoredPositionMs: Long get() = anchor.positionMs

    fun reAnchor(positionMs: Long, speed: Float, playing: Boolean) {
        anchor = Anchor(
            positionMs = positionMs.coerceAtLeast(0L),
            atNanos = timeSource(),
            speed = if (speed > 0.001f) speed else 1.0f,
            playing = playing
        )
    }

    fun positionAt(nowNanos: Long): Long {
        val a = anchor
        if (!a.playing) return a.positionMs
        val elapsedMs = (nowNanos - a.atNanos) / 1_000_000L
        val clampedElapsed = elapsedMs.coerceIn(0L, 1_000L)
        return a.positionMs + (clampedElapsed * a.speed).toLong()
    }

    fun currentPosition(): Long = positionAt(timeSource())
}
