package com.vibevault.app.data.spotify

import androidx.media3.common.Player
import com.vibevault.app.domain.model.Track
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** The page: remembers what it was asked and says what the test makes it say. */
internal class FakeWebPlayer : WebPlayer {
    override val isReady = MutableStateFlow(false)
    override val loginRequired = MutableStateFlow(false)
    override val playbackState = MutableStateFlow<WebPlaybackState?>(null)
    override val events = MutableSharedFlow<WebPlayerEvent>(extraBufferCapacity = 8)
    val calls = mutableListOf<String>()
    var alive = true

    private fun call(name: String): Boolean { calls += name; return true }
    override fun ensureStarted(spDc: String?) { call("start $spDc") }
    override suspend fun playTrack(trackId: String, positionMs: Long, upcoming: List<String>) = call("play $trackId@$positionMs $upcoming")
    override suspend fun pause() = call("pause")
    override suspend fun resume() = call("resume")
    override suspend fun seekTo(positionMs: Long) = call("seek $positionMs")
    override suspend fun setVolume(level: Float) = call("volume $level")
    override suspend fun isAlive() = alive
    override fun reload() { isReady.value = false; call("reload") }

    fun plays(trackId: String, positionMs: Long = 1, durationMs: Long = 200_000, paused: Boolean = false) {
        playbackState.value = WebPlaybackState(WebPlaybackState.TRACK + trackId, false, paused, false, positionMs, System.currentTimeMillis(), durationMs)
    }

    val plays: List<String> get() = calls.filter { it.startsWith("play ") }
}

internal class FakePlayQueue(tracks: List<Track>, index: Int = 0) : PlayQueue {
    override val queueState = MutableStateFlow(tracks)
    override val currentIndex = MutableStateFlow(index)
    override val currentTrack = MutableStateFlow(tracks.getOrNull(index))
    override val repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)

    private fun moveTo(index: Int) {
        val track = queueState.value.getOrNull(index) ?: return
        currentIndex.value = index
        currentTrack.value = track
    }

    override fun next() = moveTo(currentIndex.value + 1)
    override fun previous(forcePrevious: Boolean) = moveTo(currentIndex.value - 1)
    override fun onMediaItemTransition(index: Int) = moveTo(index)
}

/** A 22-character id, as Spotify's. */
internal fun spotifyId(name: String) = name.padEnd(22, '0')

internal fun testTrack(id: String) = Track(id = id, title = id, artist = "Artist", album = "", albumImageUrl = "", durationMs = 200_000)
