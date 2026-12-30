package com.vibevault.app.player.service

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.vibevault.app.data.spotify.PlayQueue
import com.vibevault.app.data.spotify.WebEngineState
import com.vibevault.app.data.spotify.WebPlaybackEngine
import com.vibevault.app.domain.model.Track
import com.vibevault.app.extensions.toMediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The web player as the media session sees it while Spotify plays there: the notification, lock
 * screen, Bluetooth and Android Auto show its song and position, and their buttons reach the
 * [engine]. ExoPlayer is not involved.
 */
@OptIn(UnstableApi::class)
internal class WebSessionPlayer(
    looper: Looper,
    private val engine: WebPlaybackEngine,
    private val queue: PlayQueue,
    scope: CoroutineScope,
) : SimpleBasePlayer(looper) {
    private var volume = 1f
    private var listed: List<Track> = emptyList()
    private var listedDuration = 0L
    private var playlist: List<MediaItemData> = emptyList()

    init {
        scope.launch { combine(engine.state, queue.queueState, queue.currentIndex, queue.repeatMode) { _, _, _, _ -> }.collect { invalidateState() } }
    }

    override fun getState(): State {
        val s = engine.state.value
        val builder = State.Builder().setAvailableCommands(COMMANDS).setVolume(volume).setRepeatMode(queue.repeatMode.value)
        val track = s.track ?: return builder.setPlaybackState(Player.STATE_IDLE).build()
        val (tracks, index) = sessionPlaylist(track, queue.queueState.value, queue.currentIndex.value)
        return builder
            .setPlaylist(items(tracks, index, s.durationMs))
            .setCurrentMediaItemIndex(index)
            .setPlayWhenReady(s.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (s.isLoading) Player.STATE_BUFFERING else Player.STATE_READY)
            .setContentPositionMs(s.positionSupplier())
            .build()
    }

    private fun WebEngineState.positionSupplier(): PositionSupplier {
        val position = position(System.currentTimeMillis())
        return if (isPlaying) PositionSupplier.getExtrapolating(position, 1f) else PositionSupplier.getConstant(position)
    }

    /** Built again only when the queue or the length of the song changed: this runs at every update. */
    private fun items(tracks: List<Track>, index: Int, durationMs: Long): List<MediaItemData> {
        if (tracks == listed && durationMs == listedDuration && playlist.isNotEmpty()) return playlist
        val seen = HashMap<String, Int>()
        listed = tracks
        listedDuration = durationMs
        playlist = tracks.mapIndexed { i, track ->
            val copy = seen.merge(track.id, 1, Int::plus)
            val length = if (i == index && durationMs > 0) durationMs else track.durationMs
            val item = track.toMediaItem()
            MediaItemData.Builder("${track.id}#$copy")
                .setMediaItem(item)
                .setMediaMetadata(item.mediaMetadata)
                .setDurationUs(if (length > 0) length * 1000 else C.TIME_UNSET)
                .setIsSeekable(true)
                .build()
        }
        return playlist
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) engine.resume() else engine.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        routeSeek(engine, queue, mediaItemIndex, positionMs, seekCommand)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        engine.deactivate()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        this.volume = volume
        engine.setVolume(volume)
        return Futures.immediateVoidFuture()
    }

    /** The service's session callback has already put these in the app's queue, which the engine follows. */
    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    // A controller still holding this player while ExoPlayer takes over may send these; the app's queue is the only list.
    override fun handleAddMediaItems(index: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleReplaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> =
        Futures.immediateVoidFuture()

    companion object {
        private val COMMANDS = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_RELEASE,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_VOLUME, Player.COMMAND_SET_VOLUME,
        ).build()
    }
}

/** The queue around [track]; the song alone while the queue is between two states. */
internal fun sessionPlaylist(track: Track, queue: List<Track>, index: Int): Pair<List<Track>, Int> =
    if (queue.getOrNull(index)?.id == track.id) queue to index else listOf(track) to 0

/** A seek, skip or jump from the session. Skips are debounced in the engine, so one press moves one song. */
internal fun routeSeek(engine: WebPlaybackEngine, queue: PlayQueue, index: Int, positionMs: Long, command: Int) {
    val position = if (positionMs == C.TIME_UNSET) 0 else positionMs
    when {
        command == Player.COMMAND_SEEK_TO_NEXT || command == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> engine.skipToNext()
        command == Player.COMMAND_SEEK_TO_PREVIOUS || command == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> engine.skipToPrevious()
        index == C.INDEX_UNSET || index == queue.currentIndex.value -> engine.seekTo(position)
        else -> {
            val track = queue.queueState.value.getOrNull(index) ?: return
            // The engine follows the queue; a song it cannot play goes to ExoPlayer from there.
            queue.onMediaItemTransition(index)
            engine.play(track)
            if (position > 0) engine.seekTo(position)
        }
    }
}
