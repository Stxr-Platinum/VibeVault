package com.vibevault.app.data.spotify

import androidx.media3.common.Player
import com.vibevault.app.domain.model.Track
import com.vibevault.app.player.service.SkipDebouncer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** The app's queue as the engine needs it: the queue decides what plays, the page only plays it. */
interface PlayQueue {
    val currentTrack: StateFlow<Track?>
    val currentIndex: StateFlow<Int>
    val queueState: StateFlow<List<Track>>
    val repeatMode: StateFlow<Int>
    fun next()
    fun previous(forcePrevious: Boolean = false)
    fun onMediaItemTransition(index: Int)
}

/** [track] null: the web player is not the active engine and ExoPlayer has the session. */
data class WebEngineState(
    val track: Track? = null,
    val playWhenReady: Boolean = false,
    val isLoading: Boolean = false,
    val positionMs: Long = 0,
    /** Epoch milliseconds [positionMs] was true at. */
    val positionAt: Long = 0,
    val durationMs: Long = 0,
    val error: String? = null,
    val loginRequired: Boolean = false,
) {
    val isPlaying: Boolean get() = track != null && playWhenReady && !isLoading && error == null

    fun position(now: Long): Long {
        val moved = if (isPlaying) (now - positionAt).coerceAtLeast(0) else 0
        return (positionMs + moved).coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE)
    }
}

/**
 * Plays Spotify tracks through the [WebPlayer] while Spotify is connected, following the app's
 * queue. A track asked for while the page is still warming up waits for it ([pendingWebTrack]);
 * it is never sent to another source.
 *
 * All calls on the main thread ([scope]'s dispatcher). [webProvider] is only asked for a player
 * once something is played, so nothing exists while Spotify is not connected.
 */
class WebPlaybackEngine(
    webProvider: () -> WebPlayer,
    private val queue: PlayQueue,
    private val isConnected: StateFlow<Boolean>,
    private val spDc: () -> String?,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val web by lazy(webProvider)
    private val guard = SpotifyPlaybackGuard(clock)
    private val skips = SkipDebouncer(clock = clock)

    private val _state = MutableStateFlow(WebEngineState())
    val state: StateFlow<WebEngineState> = _state.asStateFlow()

    private val _handBack = MutableSharedFlow<Track>(extraBufferCapacity = 1)
    /** The queue moved on to a track that is not Spotify's: ExoPlayer takes over with it. */
    val handBack: SharedFlow<Track> = _handBack.asSharedFlow()

    /** The track waiting for the page to be ready. */
    var pendingWebTrack: Track? = null
        private set
    private var pendingPositionMs = 0L

    private var watching: Job? = null
    private var playJob: Job? = null
    private var startTimeout: Job? = null
    private var startCheck: Job? = null
    /** The page was already loaded again for this start: a second time would not help either. */
    private var reloadedForStart = false
    private var startedAt = 0L

    /** The page has reported the active track since the last play command. */
    private var confirmed = false
    /** What the page showed before the last play command: its echo is not an answer. */
    private var uriBeforePlay: String? = null
    private var activeUri: String? = null
    private var sentOrder: List<String> = emptyList()
    private var lostCommands = 0
    private val adReloads = ArrayDeque<Long>()

    val isActive: Boolean get() = _state.value.track != null

    init {
        // The first value is the state at start-up, when nothing plays yet.
        scope.launch { isConnected.drop(1).collect { connected -> if (!connected) deactivate(command = false) } }
    }

    /** Whether [track] is this engine's to play. A downloaded file plays from the phone. */
    fun handles(track: Track?): Boolean =
        track != null && isConnected.value && track.isSpotifyOrigin() && track.localPath.isNullOrBlank()

    /** Loads the page ahead of the first play. */
    fun warmUp() {
        if (!isConnected.value) return
        watch()
        web.ensureStarted(spDc())
    }

    /** Plays [track] here; false when it is not this engine's. */
    fun play(track: Track, positionMs: Long = 0): Boolean {
        if (!handles(track)) return false
        // The tap and the queue change it makes both ask for the same track.
        if (!guard.allowPlay(track.id) && _state.value.track?.id == track.id) return true
        start(track, positionMs)
        return true
    }

    /** Shows [track] paused at [positionMs] (a restored queue); it starts on [resume]. */
    fun prepare(track: Track, positionMs: Long): Boolean {
        if (!handles(track)) return false
        if (_state.value.track?.id == track.id) return true
        setPending(track, positionMs)
        _state.value = WebEngineState(track, positionMs = positionMs, positionAt = now(), durationMs = track.durationMs)
        warmUp()
        return true
    }

    private fun start(track: Track, positionMs: Long) {
        lostCommands = 0
        reloadedForStart = false
        startedAt = clock()
        setPending(track, positionMs)
        _state.value = WebEngineState(
            track, playWhenReady = true, isLoading = true, positionMs = positionMs, positionAt = now(), durationMs = track.durationMs,
        )
        warmUp()
        if (web.loginRequired.value) onLoginRequired(true) else armTimeout()
        firePending()
    }

    private fun setPending(track: Track, positionMs: Long) {
        playJob?.cancel()
        startCheck?.cancel()
        pendingWebTrack = track
        pendingPositionMs = positionMs
        confirmed = false
    }

    private fun firePending() {
        val track = pendingWebTrack ?: return
        if (!web.isReady.value || !_state.value.playWhenReady) return
        val position = pendingPositionMs
        pendingWebTrack = null
        uriBeforePlay = web.playbackState.value?.uri
        activeUri = WebPlaybackState.TRACK + track.id
        // shortcut: the page plays this order by itself, so a queue changed meanwhile is corrected
        // only at the next song (one short gap); resend the order on change if that is noticed.
        sentOrder = upcoming().map { it.id }
        playJob = scope.launch {
            val sent = guard.command { web.playTrack(track.id, position, sentOrder) }
            if (sent || _state.value.track?.id != track.id || pendingWebTrack != null) return@launch
            // The page went away under the command: it is sent again when the next one is ready.
            if (!web.isReady.value) { setPending(track, position); warmUp() }
            else if (!reloadForStart(track, position)) fail(START_FAILED)
        }
        startCheck = scope.launch { checkStart(track, position) }
    }

    /**
     * Spotify can acknowledge a play that never reaches the player, and a page long in the
     * background can be frozen. The song would stay at 0:00 until [START_TIMEOUT_MS], so a play
     * the page has not taken after [PLAY_CHECK_MS] is sent once more, then the page is loaded again.
     */
    private suspend fun checkStart(track: Track, position: Long) {
        fun waiting() = !confirmed && pendingWebTrack == null && _state.value.run { this.track?.id == track.id && playWhenReady }
        delay(PLAY_CHECK_MS)
        if (!waiting()) return
        if (pageTookPlay()) {
            // It has the song and is fetching the sound: a slow network needs time, not a new page.
            delay(SOUND_WAIT_MS)
        } else if (web.isAlive() || web.isAlive()) {
            // Still unanswered, the first one may yet arrive: it is not sent twice.
            if (waiting() && playJob?.isActive != true) {
                Logbook.log("play not taken by the page: sent again")
                playJob = scope.launch { guard.command { web.playTrack(track.id, position, sentOrder) } }
            }
            delay(PLAY_CHECK_MS)
            if (waiting() && pageTookPlay()) delay(SOUND_WAIT_MS)
        }
        if (waiting()) reloadForStart(track, position)
    }

    private fun pageTookPlay(): Boolean {
        val page = web.playbackState.value ?: return false
        return !page.isPaused && page.uri != null && (page.uri == activeUri || page.uri != uriBeforePlay)
    }

    /** False when the page was already loaded again for this start. */
    private fun reloadForStart(track: Track, position: Long): Boolean {
        if (reloadedForStart) return false
        reloadedForStart = true
        Logbook.log("the song did not start: page loaded again")
        setPending(track, position)
        web.reload()
        return true
    }

    private fun upcoming(): List<Track> {
        if (queue.repeatMode.value == Player.REPEAT_MODE_ONE) return emptyList()
        return queue.queueState.value.drop(queue.currentIndex.value + 1).take(MAX_ORDER).takeWhile(::handles)
    }

    fun pause() {
        val s = _state.value
        if (s.track == null) return
        _state.value = s.copy(playWhenReady = false, isLoading = false, positionMs = s.position(now()), positionAt = now())
        startTimeout?.cancel()
        startCheck?.cancel()
        if (pendingWebTrack == null) command { web.pause() }
    }

    fun resume() {
        val s = _state.value
        val track = s.track ?: return
        if (s.error != null) return retry()
        if (s.playWhenReady) return
        if (pendingWebTrack != null || !confirmed || !web.isReady.value) return start(track, s.position(now()))
        _state.value = s.copy(playWhenReady = true, positionAt = now())
        // A frozen page is found by the short ping, not by the command's long timeout.
        scope.launch { if (!guard.command { web.isAlive() && web.resume() } && _state.value.track?.id == track.id) start(track, s.positionMs) }
    }

    fun seekTo(positionMs: Long) {
        val s = _state.value
        if (s.track == null) return
        _state.value = s.copy(positionMs = positionMs, positionAt = now())
        if (pendingWebTrack != null) pendingPositionMs = positionMs else command { web.seekTo(positionMs) }
    }

    /** A user's skip. One press can arrive twice (notification and headset): only the first counts. */
    fun skipToNext() {
        if (isActive && skips.tryAccept(forward = true)) advance()
    }

    fun skipToPrevious() {
        val s = _state.value
        val track = s.track ?: return
        if (!skips.tryAccept(forward = false)) return
        if (s.position(now()) > RESTART_AFTER_MS) return seekTo(0)
        queue.previous()
        // Already the first song: it starts again.
        if (queue.currentTrack.value?.id == track.id) start(track, 0)
    }

    fun setVolume(level: Float) = command { web.setVolume(level) }

    /** After an error or a cancelled login. */
    fun retry() {
        val s = _state.value
        start(s.track ?: return, s.positionMs)
    }

    /** The user closed the login without signing in. */
    fun loginDismissed() = fail(LOGIN_NEEDED)

    /** ExoPlayer takes over: the page is paused and this engine lets go of the session. */
    fun deactivate(command: Boolean = true) {
        if (!isActive) return
        playJob?.cancel()
        startTimeout?.cancel()
        startCheck?.cancel()
        pendingWebTrack = null
        activeUri = null
        _state.value = WebEngineState()
        if (command) command { web.pause() }
    }

    private fun command(block: suspend () -> Boolean) {
        scope.launch { guard.command(block) }
    }

    /** On to the queue's next song; [watch] plays it when the queue moves. */
    private fun advance() {
        val track = _state.value.track ?: return
        val index = queue.currentIndex.value
        queue.next()
        val sameSong = queue.currentTrack.value?.id == track.id
        if (!sameSong) return
        when {
            // The same song twice in a row, or a queue of one song on repeat.
            queue.currentIndex.value != index || queue.repeatMode.value == Player.REPEAT_MODE_ALL -> start(track, 0)
            // Nothing follows (yet: the queue may be loading more).
            else -> {
                val s = _state.value
                _state.value = s.copy(playWhenReady = false, isLoading = false, positionMs = s.durationMs, positionAt = now())
                command { web.pause() }
            }
        }
    }

    private fun songEnded() {
        val track = _state.value.track ?: return
        if (queue.repeatMode.value == Player.REPEAT_MODE_ONE) start(track, 0) else advance()
    }

    // --- following the page and the queue ---------------------------------------

    private fun watch() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            launch { queue.currentTrack.collect(::onQueueTrack) }
            launch { web.isReady.collect(::onReady) }
            launch { web.loginRequired.collect(::onLoginRequired) }
            launch { web.playbackState.collect { it?.let(::onPageState) } }
            launch { web.events.collect(::onEvent) }
        }
    }

    private fun onQueueTrack(track: Track?) {
        val active = _state.value.track ?: return
        when {
            track == null -> deactivate()
            track.id == active.id -> Unit
            handles(track) -> play(track)
            else -> { deactivate(); _handBack.tryEmit(track) }
        }
    }

    private fun onReady(ready: Boolean) {
        val s = _state.value
        val track = s.track ?: return
        if (ready) return firePending()
        // The page was lost (renderer killed, token stale): the song goes on where it was.
        if (pendingWebTrack != null || !confirmed) return
        setPending(track, s.position(now()))
        _state.value = s.copy(isLoading = s.playWhenReady, positionMs = pendingPositionMs, positionAt = now())
        if (s.playWhenReady) armTimeout()
    }

    private fun onLoginRequired(required: Boolean) {
        val s = _state.value
        if (s.loginRequired == required || s.track == null) return
        _state.value = s.copy(loginRequired = required)
        // The user is typing their password: the clock starts again once they are done.
        if (required) startTimeout?.cancel() else if (s.isLoading) armTimeout()
    }

    private fun onEvent(event: WebPlayerEvent) {
        val s = _state.value
        val track = s.track ?: return
        when (event) {
            WebPlayerEvent.AdAhead -> songEnded()
            WebPlayerEvent.CommandLost -> if (s.playWhenReady && lostCommands < MAX_LOST) {
                lostCommands++
                setPending(track, s.position(now()))
                playJob = scope.launch { delay(LOST_RETRY_MS); firePending() }
            }
            is WebPlayerEvent.Refused -> fail("Spotify refused playback for this account (${event.status}).")
        }
    }

    private fun onPageState(page: WebPlaybackState) {
        val s = _state.value
        val track = s.track ?: return
        if (pendingWebTrack != null || guard.isDuplicate(page)) return
        if (page.isAd) return onAd(track, s)
        val uri = page.uri ?: return
        if (uri != activeUri) {
            if (!confirmed) {
                if (uri == uriBeforePlay) return
                // Another song of the order: Spotify could not play this one and went on. Any other
                // uri is this song under the id Spotify plays it by in the account's country.
                if (page.trackId in sentOrder) return movedOn(page)
                activeUri = uri
            } else if (page.trackId != null && page.trackId == upcoming().firstOrNull()?.id) {
                return movedOn(page)
            } else {
                // The queue changed since the order was sent, or Spotify's autoplay began.
                return songEnded()
            }
        }
        // The end of the last song: paused, back at 0 or at its end.
        val nearEnd = s.durationMs > 0 && s.position(now()) >= s.durationMs - END_MARGIN_MS
        if (confirmed && s.playWhenReady && page.isPaused && nearEnd && (page.positionMs == 0L || page.positionMs >= page.durationMs - END_MARGIN_MS)) {
            return songEnded()
        }
        apply(track, page)
    }

    /** The page went on to the next song by itself: the queue and the session follow without a new command. */
    private fun movedOn(page: WebPlaybackState) {
        val index = queue.currentIndex.value
        val at = queue.queueState.value.withIndex().firstOrNull { it.index > index && it.value.id == page.trackId } ?: return
        activeUri = page.uri
        confirmed = false
        // Before the queue moves, or onQueueTrack would play it again.
        _state.value = _state.value.copy(track = at.value)
        apply(at.value, page)
        queue.onMediaItemTransition(at.index)
    }

    private fun apply(track: Track, page: WebPlaybackState) {
        val s = _state.value
        // Just after a command the page still shows what was before it; later, a pause seen here
        // was made elsewhere (a call, headphones, another device).
        val intent = if (confirmed && guard.acceptsRemoteChange()) !page.isPaused else s.playWhenReady
        val sounding = !page.isPaused && !page.isBuffering
        if (sounding) {
            if (!confirmed) Logbook.log("song heard ${clock() - startedAt} ms after it was asked for")
            confirmed = true
            lostCommands = 0
            startTimeout?.cancel()
            startCheck?.cancel()
        }
        _state.value = s.copy(
            track = track,
            playWhenReady = intent,
            isLoading = intent && (page.isBuffering || !confirmed),
            positionMs = page.positionAt(now()),
            positionAt = now(),
            durationMs = page.durationMs.takeIf { it > 0 } ?: track.durationMs,
            error = if (sounding) null else s.error,
        )
    }

    /**
     * An ad became the page's song in spite of [AdBlock]: Spotify then refuses every command until
     * the page is loaded again, so it is, and the song that was due starts on the new page.
     */
    private fun onAd(track: Track, s: WebEngineState) {
        val t = clock()
        while (adReloads.isNotEmpty() && t - adReloads.first() > AD_WINDOW_MS) adReloads.removeFirst()
        if (adReloads.size >= MAX_AD_RELOADS) return fail("Spotify is playing an ad. Try again in a moment.")
        adReloads.addLast(t)
        val ended = confirmed
        setPending(track, if (ended) 0 else s.positionMs)
        web.reload()
        if (ended) songEnded() else { _state.value = s.copy(isLoading = true); armTimeout() }
    }

    private fun armTimeout() {
        startTimeout?.cancel()
        startTimeout = scope.launch {
            delay(START_TIMEOUT_MS)
            fail(START_FAILED)
        }
    }

    /** One message with a retry; the track stays here, no other source is asked. */
    private fun fail(message: String) {
        val s = _state.value
        val track = s.track ?: return
        startTimeout?.cancel()
        setPending(track, s.position(now()))
        _state.value = s.copy(playWhenReady = false, isLoading = false, loginRequired = false, error = message, positionMs = pendingPositionMs, positionAt = now())
    }

    companion object {
        const val START_TIMEOUT_MS = 45_000L
        const val PLAY_CHECK_MS = 4_000L
        private const val SOUND_WAIT_MS = 15_000L
        const val START_FAILED = "Spotify did not start playing. Check your connection and try again."
        const val LOGIN_NEEDED = "Log in to Spotify to play this song."
        private const val MAX_ORDER = 20
        private const val RESTART_AFTER_MS = 3_000L
        private const val END_MARGIN_MS = 1_500L
        private const val MAX_LOST = 2
        private const val LOST_RETRY_MS = 500L
        private const val MAX_AD_RELOADS = 3
        private const val AD_WINDOW_MS = 120_000L
    }
}
