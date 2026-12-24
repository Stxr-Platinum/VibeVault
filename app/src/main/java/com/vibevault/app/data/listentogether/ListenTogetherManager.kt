/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.listentogether

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.music.innertube.YouTube
import com.music.innertube.models.WatchEndpoint
import com.vibevault.app.constants.ListenTogetherSmartResyncKey
import com.vibevault.app.constants.ListenTogetherSyncVolumeKey
import com.vibevault.app.domain.model.Track
import com.vibevault.app.extensions.currentMetadata
import com.vibevault.app.extensions.metadata
import com.vibevault.app.extensions.toMediaItem
import com.vibevault.app.models.MediaMetadata
import com.vibevault.app.models.MediaMetadata.Album
import com.vibevault.app.models.MediaMetadata.Artist
import com.vibevault.app.models.toMediaMetadata
import com.vibevault.app.playback.PlayerConnection
import com.vibevault.app.playback.queues.YouTubeQueue
import com.vibevault.app.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manager that bridges the Listen Together WebSocket client with the music player.
 * Handles syncing playback actions between connected users.
 */
@Singleton
class ListenTogetherManager @Inject constructor(
    private val client: ListenTogetherClient,
    @ApplicationContext private val context: Context
) {
    companion object {
        private const val TAG = "ListenTogetherManager"
        // Debounce threshold for playback syncs - prevents excessive seeking/pausing
        private const val SYNC_DEBOUNCE_THRESHOLD_MS = 300L
        // Position tolerance - only seek if difference exceeds this (prevents micro-adjustments)
        private const val POSITION_TOLERANCE_MS = 1000L
        // Large position tolerance - only seek during playback if difference exceeds this
        // This prevents interrupting active playback for small drifts
        private const val PLAYBACK_POSITION_TOLERANCE_MS = 2000L
    }

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    init {
        initialize()
        observePreferences()
    }
    
    private var playerConnection: PlayerConnection? = null
    private var eventCollectorJob: Job? = null
    private var queueObserverJob: Job? = null
    private var volumeObserverJob: Job? = null
    private var playerListenerRegistered = false

    private val syncHostVolumeEnabled = MutableStateFlow(true)
    private val smartResyncEnabled = MutableStateFlow(true)
    private var lastSyncedVolume: Float? = null
    private var previousMuteState: Boolean? = null
    private var muteForcedByPreference = false

    private var lastRole: RoomRole = RoomRole.NONE
    
    // Whether we're currently syncing (to prevent feedback loops)
    @Volatile
    private var isSyncing = false
    
    // Track the last state we synced to avoid duplicate events
    private var lastSyncedIsPlaying: Boolean? = null
    private var lastSyncedTrackId: String? = null
    
    // Track last sync action time for debouncing (prevents excessive seeking/pausing)
    private var lastSyncActionTime: Long = 0L
    
    // Track ID being buffered
    private var bufferingTrackId: String? = null
    
    // Track active sync job to cancel it if a better update arrives
    private var activeSyncJob: Job? = null
    
    // Generation ID for track changes - incremented on each new track change
    // Used to prevent old coroutines from overwriting newer track loads
    private var currentTrackGeneration: Int = 0

    // Pending sync to apply after buffering completes for guest
    private var pendingSyncState: SyncStatePayload? = null

    // Track if a buffer-complete arrived before the pending sync was ready
    private var bufferCompleteReceivedForTrack: String? = null

    // Expose client state
    val connectionState = client.connectionState
    val roomState = client.roomState
    val role = client.role
    val userId = client.userId
    val pingMs = client.pingMs
    val pendingJoinRequests = client.pendingJoinRequests
    val bufferingUsers = client.bufferingUsers
    val logs = client.logs
    val events = client.events
    val blockedUsernames = client.blockedUsernames
    val pendingSuggestions = client.pendingSuggestions

    val isInRoom: Boolean get() = client.isInRoom
    val isHost: Boolean get() = client.isHost
    val hasPersistedSession: Boolean get() = client.hasPersistedSession
    
    // Chat state
    private val _chatMessages = MutableStateFlow<List<ChatMessagePayload>>(emptyList())
    val chatMessages = _chatMessages

    private val _unreadMessageCount = MutableStateFlow(0)
    val unreadMessageCount: StateFlow<Int> = _unreadMessageCount.asStateFlow()

    fun markChatAsRead() {
        _unreadMessageCount.value = 0
    }
    
    // Emits track ID when a guest receives a track change — UI observes this to auto-open player
    private val _guestTrackChanged = MutableStateFlow<String?>(null)
    val guestTrackChanged = _guestTrackChanged.asStateFlow()
    
    fun clearGuestTrackChanged() {
        _guestTrackChanged.value = null
    }
    
    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            try {
                if (isSyncing || !isHost || !isInRoom) return
                
                val connection = playerConnection ?: return
                val player = connection.player

                Timber.tag(TAG).d("Play state changed: $playWhenReady (reason: $reason)")
                
                // ALWAYS ensure track is synced before play/pause
                val currentTrackId = player.currentMediaItem?.mediaId
                if (currentTrackId != null && currentTrackId != lastSyncedTrackId) {
                    Timber.tag(TAG)
                        .d("[SYNC] Sending track change before play state: track = $currentTrackId")
                    player.currentMetadata?.let { metadata ->
                        sendTrackChangeInternal(metadata)
                        lastSyncedTrackId = currentTrackId
                        // Reset play state since server resets IsPlaying on track change
                        lastSyncedIsPlaying = false
                    }
                    // ALWAYS send play state after track change if host is playing
                    // Server sets IsPlaying=false on track change, so we must send it
                    if (playWhenReady) {
                        Timber.tag(TAG).d("[SYNC] Host is playing, sending PLAY after track change")
                        lastSyncedIsPlaying = true
                        val position = player.currentPosition
                        client.sendPlaybackAction(PlaybackActions.PLAY, position = position)
                    }
                    return
                }
                
                // Only send play/pause if track is already synced
                sendPlayState(playWhenReady, player)
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in onPlayWhenReadyChanged")
            }
        }
        
        private fun sendPlayState(playWhenReady: Boolean, player: Player) {
            try {
                val position = player.currentPosition
                
                if (playWhenReady) {
                    Timber.tag(TAG).d("Host sending PLAY at position $position")
                    client.sendPlaybackAction(PlaybackActions.PLAY, position = position)
                    lastSyncedIsPlaying = true
                } else if (!playWhenReady && (lastSyncedIsPlaying == true)) {
                    Timber.tag(TAG).d("Host sending PAUSE at position $position")
                    client.sendPlaybackAction(PlaybackActions.PAUSE, position = position)
                    lastSyncedIsPlaying = false
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in sendPlayState")
            }
        }
        
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            try {
                if (isSyncing || !isHost || !isInRoom) return
                if (mediaItem == null) return
                
                val connection = playerConnection ?: return
                val player = connection.player
                
                val trackId = mediaItem.mediaId.split("/").lastOrNull() ?: mediaItem.mediaId
                if (trackId.isBlank() || trackId == lastSyncedTrackId) return
                
                lastSyncedTrackId = trackId
                // Reset play state tracking since server resets IsPlaying on track change
                lastSyncedIsPlaying = false
                
                // Get metadata and send track change
                val metadata = player.currentMetadata
                    ?: mediaItem.metadata
                    ?: connection.queueWindows.value.find { (it.mediaId.split("/").lastOrNull() ?: it.mediaId) == trackId }?.metadata

                val safeDuration = if ((metadata?.duration ?: 0) > 0) {
                    metadata!!.duration
                } else if (player.duration > 0) {
                    (player.duration / 1000).toInt()
                } else {
                    180
                }

                val finalMetadata = if (metadata != null) {
                    if (metadata.duration <= 0) metadata.copy(duration = safeDuration) else metadata
                } else {
                    MediaMetadata(
                        id = trackId,
                        title = mediaItem.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() } ?: "Track $trackId",
                        artists = listOf(MediaMetadata.Artist(id = "", name = mediaItem.mediaMetadata.artist?.toString() ?: "Unknown Artist")),
                        duration = safeDuration,
                        thumbnailUrl = mediaItem.mediaMetadata.artworkUri?.toString() ?: mediaItem.mediaMetadata.extras?.getString("artwork_uri")
                    )
                }

                Timber.tag(TAG).d("Host sending track change: ${finalMetadata.title} (id=$trackId)")
                sendTrackChange(finalMetadata)
                
                // ALWAYS send PLAY after track change if host is currently playing
                // Server sets IsPlaying=false on track change, so we must re-send it
                val isPlaying = player.playWhenReady
                if (isPlaying) {
                    Timber.tag(TAG).d("Host is playing during track change, sending PLAY")
                    lastSyncedIsPlaying = true
                    val position = player.currentPosition
                    client.sendPlaybackAction(PlaybackActions.PLAY, position = position)
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in onMediaItemTransition")
            }
        }
        
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            try {
                if (isSyncing || !isHost || !isInRoom) return
                
                // Only send seek if it was a user-initiated seek
                if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    Timber.tag(TAG).d("Host sending SEEK to ${newPosition.positionMs}")
                    client.sendPlaybackAction(PlaybackActions.SEEK, position = newPosition.positionMs)
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error in onPositionDiscontinuity")
            }
        }
    }

    /**
     * Set the player connection for playback sync.
     * Should be called when PlayerConnection is available.
     */
    fun setPlayerConnection(connection: PlayerConnection?) {
        Timber.tag(TAG).d("setPlayerConnection: ${connection != null}, isInRoom: $isInRoom")
        
        try {
            // Remove old listener and callback safely
            val oldConnection = playerConnection
            if (playerListenerRegistered && oldConnection != null) {
                try {
                    oldConnection.player.removeListener(playerListener)
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error removing old player listener")
                }
                playerListenerRegistered = false
            }
            oldConnection?.shouldBlockPlaybackChanges = null
            oldConnection?.onSkipPrevious = null
            oldConnection?.onSkipNext = null
            oldConnection?.onRestartSong = null
            
            playerConnection = connection
            
            // Set up playback blocking for guests
            connection?.shouldBlockPlaybackChanges = {
                // Block if we're in a room as a guest (not host)
                isInRoom && !isHost
            }
            
            // Add listener if in room
            if (connection != null && isInRoom) {
                try {
                    connection.player.addListener(playerListener)
                    playerListenerRegistered = true
                    Timber.tag(TAG).d("Added player listener for room sync")
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to add player listener")
                    playerListenerRegistered = false
                }
                
                // Hook up skip actions
                connection.onSkipPrevious = {
                    try {
                        if (isHost && !isSyncing) {
                            Timber.tag(TAG).d("Host Skip Previous triggered")
                            client.sendPlaybackAction(PlaybackActions.SKIP_PREV)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onSkipPrevious")
                    }
                }
                connection.onSkipNext = {
                try {
                        if (isHost && !isSyncing) {
                            Timber.tag(TAG).d("Host Skip Next triggered")
                            client.sendPlaybackAction(PlaybackActions.SKIP_NEXT)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onSkipNext")
                    }
                }
                
                // Hook up restart action
                connection.onRestartSong = {
                    try {
                        if (isHost && !isSyncing) {
                            Timber.tag(TAG).d("Host Restart Song triggered (sending 1ms as 0ms workaround)")
                            client.sendPlaybackAction(PlaybackActions.SEEK, position = 1L)
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error in onRestartSong")
                    }
                }
            }

            // Start/stop queue observation based on role
            if (connection != null && isInRoom && isHost) {
                startQueueSyncObservation()
                startHeartbeat()
                startVolumeSyncObservation()
            } else {
                stopQueueSyncObservation()
                stopHeartbeat()
                stopVolumeSyncObservation()
            }
            updateGuestMuteState()
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Error in setPlayerConnection")
        }
    }

    private fun observePreferences() {
        scope.launch {
            context.dataStore.data
                .map { it[ListenTogetherSyncVolumeKey] ?: true }
                .distinctUntilChanged()
                .collect { enabled ->
                    syncHostVolumeEnabled.value = enabled
                }

            context.dataStore.data
                .map { it[ListenTogetherSmartResyncKey] ?: true }
                .distinctUntilChanged()
                .collect { enabled ->
                    smartResyncEnabled.value = enabled
                }
        }
    }

    /**
    * Initialize event collection. Should be called once at app start.
     */
    fun initialize() {
        Timber.tag(TAG).d("Initializing ListenTogetherManager")
        eventCollectorJob?.cancel()
        eventCollectorJob = scope.launch {
            client.events.collect { event ->
                try {
                    Timber.tag(TAG).d("Received event: $event")
                    handleEvent(event)
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error handling event: $event")
                }
            }
        }
        
        // Role change listener
        scope.launch {
            role.collect { newRole ->
                try {
                    val previousRole = lastRole
                    lastRole = newRole

                    val wasHost = previousRole == RoomRole.HOST
                    if (newRole == RoomRole.HOST && !wasHost) {
                        val connection = playerConnection
                        if (connection != null) {
                            Timber.tag(TAG).d("Role changed to HOST, starting sync services")
                            startQueueSyncObservation()
                            startHeartbeat()
                            startVolumeSyncObservation()
                            // Re-register listener if needed
                            if (!playerListenerRegistered) {
                                try {
                                    connection.player.addListener(playerListener)
                                    playerListenerRegistered = true
                                } catch (e: Exception) {
                                    Timber.tag(TAG).e(e, "Failed to add player listener on role change")
                                }
                            }
                        }
                    } else if (newRole != RoomRole.HOST && wasHost) {
                        Timber.tag(TAG).d("Role changed from HOST, stopping sync services")
                        stopQueueSyncObservation()
                        stopHeartbeat()
                        stopVolumeSyncObservation()
                    }
                    updateGuestMuteState()
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error in role change handler")
                }
            }
        }
    }

    private fun handleEvent(event: ListenTogetherEvent) {
        when (event) {
            is ListenTogetherEvent.Connected -> {
                Timber.tag(TAG).d("Connected to server with userId: ${event.userId}")
            }
            
            is ListenTogetherEvent.RoomCreated -> {
                Timber.tag(TAG).d("Room created: ${event.roomCode}")
                try {
                    // Register player listener for host
                    val connection = playerConnection
                    val player = connection?.player
                    if (player != null && !playerListenerRegistered) {
                        try {
                            player.addListener(playerListener)
                            playerListenerRegistered = true
                            Timber.tag(TAG).d("Added player listener as host")
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to add player listener on room create")
                        }
                    }
                    // Initialize sync state
                    lastSyncedIsPlaying = player?.playWhenReady
                    lastSyncedTrackId = player?.currentMediaItem?.mediaId

                    // If there's already a track loaded, send it to the server
                    player?.currentMetadata?.let { metadata ->
                        Timber.tag(TAG).d("Room created with existing track: ${metadata.title}")
                        // Send track change so server has the current track info
                        sendTrackChangeInternal(metadata)
                        // If host is already playing, immediately send PLAY with current position
                        val isPlaying = player.playWhenReady
                        if (isPlaying) {
                            lastSyncedIsPlaying = true
                            val position = player.currentPosition
                            Timber.tag(TAG).d("Host already playing on room create, sending PLAY at $position")
                            client.sendPlaybackAction(PlaybackActions.PLAY, position = position)
                        }
                    }
                    startQueueSyncObservation()
                    startHeartbeat()
                    startVolumeSyncObservation()
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error handling RoomCreated event")
                }
            }
            
            is ListenTogetherEvent.JoinApproved -> {
                Timber.tag(TAG).d("Join approved for room: ${event.roomCode}")
                // Save current mute state before joining as guest so we can restore it on leave
                saveMuteStateOnJoin()
                // Apply the full initial state including queue
                applyPlaybackState(
                    currentTrack = event.state.currentTrack,
                    isPlaying = event.state.isPlaying,
                    position = event.state.position,
                    queue = event.state.queue
                    // bypassBuffer=false (default) for initial join buffer sync
                )
                applyHostVolumeIfNeeded(event.state.volume)
                updateGuestMuteState()
            }
            
            is ListenTogetherEvent.PlaybackSync -> {
                Timber.tag(TAG).d("PlaybackSync received: ${event.action.action}")
                // Guests handle all sync actions. Host should also apply queue ops.
                val actionType = event.action.action
                val isQueueOp = actionType == PlaybackActions.QUEUE_ADD ||
                        actionType == PlaybackActions.QUEUE_REMOVE ||
                        actionType == PlaybackActions.QUEUE_CLEAR
                if (!isHost || isQueueOp) {
                    handlePlaybackSync(event.action)
                }
            }
            
            is ListenTogetherEvent.UserJoined -> {
                Timber.tag(TAG).d("[SYNC] User joined: ${event.username}")
                // When a new user joins, host should send current track immediately
                if (isHost) {
                    try {
                        val connection = playerConnection
                        val player = connection?.player
                        player?.currentMetadata?.let { metadata ->
                            Timber.tag(TAG).d("[SYNC] Sending current track to newly joined user: ${metadata.title}")
                            sendTrackChangeInternal(metadata)
                            // If host is currently playing, also send PLAY with current position so the guest jumps to the live position
                            if (player.playWhenReady) {
                                val pos = player.currentPosition
                                Timber.tag(TAG).d("[SYNC] Host playing, sending PLAY at $pos for new joiner")
                                client.sendPlaybackAction(PlaybackActions.PLAY, position = pos)
                            }
                            // Don't send play state - let buffering complete first
                        }
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Error handling UserJoined event")
                    }
                }
            }

            is ListenTogetherEvent.BufferWait -> {
                Timber.tag(TAG).d("BufferWait: waiting for ${event.waitingFor.size} users")
            }
            
            is ListenTogetherEvent.BufferComplete -> {
                Timber.tag(TAG).d("BufferComplete for track: ${event.trackId}")
                if (!isHost && bufferingTrackId == event.trackId) {
                    bufferCompleteReceivedForTrack = event.trackId
                    applyPendingSyncIfReady()
                }
            }
            
            is ListenTogetherEvent.SyncStateReceived -> {
                Timber.tag(TAG).d("SyncStateReceived: playing=${event.state.isPlaying}, pos=${event.state.position}, track=${event.state.currentTrack?.id}")
                if (!isHost) {
                    handleSyncState(event.state)
                }
            }
            
            is ListenTogetherEvent.Kicked -> {
                Timber.tag(TAG).d("Kicked from room: ${event.reason}")
                cleanup()
            }
            
            is ListenTogetherEvent.Disconnected -> {
                Timber.tag(TAG).d("Disconnected from server")
                // Don't cleanup on disconnect - we might reconnect
                // cleanup() is called when leaving room intentionally or when kicked
            }

            is ListenTogetherEvent.Reconnecting -> {
                Timber.tag(TAG).d("Reconnecting: attempt ${event.attempt}/${event.maxAttempts}")
            }
            
            is ListenTogetherEvent.Reconnected -> {
                Timber.tag(TAG).d("Reconnected to room: ${event.roomCode}, isHost: ${event.isHost}")
                try {
                    // Re-register player listener
                    val connection = playerConnection
                    val player = connection?.player
                    if (player != null && !playerListenerRegistered) {
                        try {
                            player.addListener(playerListener)
                            playerListenerRegistered = true
                            Timber.tag(TAG).d("Re-added player listener after reconnect")
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to re-add player listener after reconnect")
                        }
                    }
                    
                    // Sync state based on role
                    if (event.isHost) {
                        // Host: only send sync if necessary
                        lastSyncedIsPlaying = player?.playWhenReady
                        lastSyncedTrackId = player?.currentMediaItem?.mediaId
                        
                        val currentMetadata = player?.currentMetadata
                        if (currentMetadata != null) {
                            // Check if server already has the right track (from event.state)
                            val serverTrackId = event.state.currentTrack?.id
                            if (serverTrackId != currentMetadata.id) {
                                Timber.tag(TAG).d("Reconnected as host, server track ($serverTrackId) differs from local (${currentMetadata.id}), syncing")
                                sendTrackChangeInternal(currentMetadata)
                            } else {
                                Timber.tag(TAG).d("Reconnected as host, server already has current track $serverTrackId")
                            }
                            
                            // Small delay before sending play state to let connection stabilize
                            scope.launch {
                                delay(500)
                                try {
                                    val currentPlayer = playerConnection?.player
                                    if (currentPlayer?.playWhenReady == true) {
                                        val pos = currentPlayer.currentPosition
                                        Timber.tag(TAG)
                                            .d("Reconnected host is playing, sending PLAY at $pos")
                                        client.sendPlaybackAction(PlaybackActions.PLAY, position = pos)
                                    }
                                } catch (e: Exception) {
                                    Timber.tag(TAG).e(e, "Error sending play state after reconnect")
                                }
                            }
                        }
                    } else {
                        // Guest: ALWAYS sync to host's state after reconnection
                        Timber.tag(TAG).d("Reconnected as guest, syncing to host's current state")
                        applyPlaybackState(
                            currentTrack = event.state.currentTrack,
                            isPlaying = event.state.isPlaying,
                            position = event.state.position,
                            queue = event.state.queue,
                            bypassBuffer = true  // Reconnect: bypass buffer protocol
                        )
                        applyHostVolumeIfNeeded(event.state.volume)
                        
                        // Immediately request fresh sync after a short delay to catch live position
                        // but only if smart resync is enabled
                        scope.launch {
                            delay(1000)
                            if (isInRoom && !isHost && smartResyncEnabled.value) {
                                Timber.tag(TAG).d("Requesting fresh sync after reconnect (Smart Resync)")
                                requestSync()
                            }
                        }
                    }
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error handling Reconnected event")
                }
            }
            
            is ListenTogetherEvent.UserReconnected -> {
                Timber.tag(TAG).d("User reconnected: ${event.username}")
                // No action needed - reconnected user already synced via reconnect state
            }
            
            is ListenTogetherEvent.UserDisconnected -> {
                Timber.tag(TAG).d("User temporarily disconnected: ${event.username}")
                // User might reconnect, no action needed
            }

            is ListenTogetherEvent.HostChanged -> {
                Timber.tag(TAG).d("Host changed: new host is ${event.newHostName} (${event.newHostId})")
                val wasHost = isHost
                val nowIsHost = event.newHostId == userId.value
                
                if (wasHost && !nowIsHost) {
                    // Lost host role
                    Timber.tag(TAG).d("Local user lost host role")
                    stopQueueSyncObservation()
                    stopVolumeSyncObservation()
                    if (playerListenerRegistered) {
                        playerConnection?.player?.removeListener(playerListener)
                        playerListenerRegistered = false
                    }
                    // Restore guest mute state since we're now a guest
                    updateGuestMuteState()
                } else if (!wasHost && nowIsHost) {
                    // Gained host role
                    Timber.tag(TAG).d("Local user gained host role")
                    updateGuestMuteState() // This will restore mute state since we're now host

                    // Register player listener
                    val connection = playerConnection
                    val player = connection?.player
                    if (player != null && !playerListenerRegistered) {
                        try {
                            player.addListener(playerListener)
                            playerListenerRegistered = true
                            Timber.tag(TAG).d("Added player listener as new host")
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to add player listener on host transfer")
                        }
                    }

                    // Start the queue and volume sync observations now that we're host
                    startQueueSyncObservation()
                    startVolumeSyncObservation()

                    // Send current player state to guests
                    val metadata = player?.currentMetadata
                    if (metadata != null) {
                        Timber.tag(TAG).d("New host sending current track: ${metadata.title}")
                        sendTrackChangeInternal(metadata)
                        
                        // If currently playing, send play state
                        if (player.playWhenReady) {
                            val position = player.currentPosition
                            Timber.tag(TAG).d("New host is playing, sending PLAY at $position")
                            client.sendPlaybackAction(PlaybackActions.PLAY, position = position)
                        }
                    }
                }
            }
            
            is ListenTogetherEvent.JoinRequestReceived -> {
                Timber.tag(TAG).d("Join request received from ${event.username}")
                // UI already handles this via pendingJoinRequests flow
            }

            is ListenTogetherEvent.LocalSuggestionApproved -> {
                try {
                    val mediaMetadata = event.payload.trackInfo.toMediaMetadata()
                    val mediaItem = mediaMetadata.toMediaItem()
                    playerConnection?.playNext(mediaItem)
                    Timber.tag(TAG).d("Approved suggestion added to queue: ${mediaMetadata.title}")
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Error adding approved suggestion to queue")
                }
            }
            
            is ListenTogetherEvent.ConnectionError -> {
                Timber.tag(TAG).e("Connection error: ${event.error}")
                cleanup()
            }

            is ListenTogetherEvent.ChatMessageReceived -> {
                Timber.tag(TAG).d("Chat message received from ${event.payload.username}")
                val exists = _chatMessages.value.any { it.timestamp == event.payload.timestamp && it.userId == event.payload.userId }
                if (!exists) {
                    _chatMessages.value = _chatMessages.value + event.payload
                    if (event.payload.userId != userId.value) {
                        _unreadMessageCount.value++
                    }
                } else {
                    Timber.tag(TAG).w("Ignoring duplicate chat message from ${event.payload.username}")
                }
            }

            else -> { /* Other events handled by UI */ }
        }
    }
    
    private fun cleanup() {
        if (lastRole == RoomRole.GUEST) {
            restoreGuestMuteState()
        }
        if (playerListenerRegistered) {
            playerConnection?.player?.removeListener(playerListener)
            playerListenerRegistered = false
        }
        stopQueueSyncObservation()
        stopHeartbeat()
        stopVolumeSyncObservation()
        // Note: Don't clear shouldBlockPlaybackChanges callback - it checks isInRoom dynamically
        lastSyncedIsPlaying = null
        lastSyncedTrackId = null
        bufferingTrackId = null
        isSyncing = false
        bufferCompleteReceivedForTrack = null
        lastRole = RoomRole.NONE
        lastSyncActionTime = 0L  // Reset sync debouncing
        ++currentTrackGeneration  // Increment to invalidate any pending track-change coroutines
        _chatMessages.value = emptyList() // Clear chat on room leave
        _unreadMessageCount.value = 0
    }

    private fun updateGuestMuteState() {
        // Guests are no longer forced to mute - they can hear the music too
        val connection = playerConnection ?: return
        // Just restore any previously forced mute state (should typically be none)
        restoreGuestMuteState()
    }
    
    /**
     * Save the current mute state when joining a room as guest.
     * This allows us to restore it when leaving the room.
     */
    private fun saveMuteStateOnJoin() {
        val connection = playerConnection ?: return
        // Only save if we haven't already saved (avoid overwriting on role changes)
        if (previousMuteState == null) {
            previousMuteState = connection.isMuted.value
            Timber.tag(TAG).d("Saved mute state on join: ${previousMuteState}")
        }
    }

    /**
     * Restore the mute state that was saved when joining the room.
     * This is called when leaving the room to ensure the user's
     * mute preference is restored to what it was before joining Listen Together.
     */
    private fun restoreGuestMuteState() {
        val connection = playerConnection ?: return
        val savedState = previousMuteState
        
        if (savedState != null) {
            Timber.tag(TAG).d("Restoring mute state on leave: was muted=$savedState, currently muted=${connection.isMuted.value}")
            connection.setMuted(savedState)
        } else {
            // No saved state means we never properly saved (e.g., player wasn't ready on join)
            // In this case, if currently muted, unmute as a fallback
            if (connection.isMuted.value) {
                Timber.tag(TAG).d("No saved mute state on leave, unmuting player as fallback")
                connection.setMuted(false)
            }
        }
        
        previousMuteState = null
        muteForcedByPreference = false
    }

    private fun applyHostVolumeIfNeeded(volume: Float?) {
        if (!syncHostVolumeEnabled.value || isHost || !isInRoom) return
        val connection = playerConnection ?: return
        val target = volume?.coerceIn(0f, 1f) ?: return
        connection.service.playerVolume.value = target
    }

    private fun applyPendingSyncIfReady() {
        val pending = pendingSyncState ?: return
        val pendingTrackId = pending.currentTrack?.id ?: bufferingTrackId ?: return
        val completeForTrack = bufferCompleteReceivedForTrack

        if (completeForTrack != pendingTrackId) return

        val connection = playerConnection ?: return
        val player = connection.player

        Timber.tag(TAG).d("Applying pending sync: track=$pendingTrackId, pos=${pending.position}, play=${pending.isPlaying}")
        isSyncing = true

        val targetPos = pending.position
        val posDiff = kotlin.math.abs(player.currentPosition - targetPos)
        val willPlay = pending.isPlaying
        
        // Use appropriate tolerance based on whether we're about to play
        val tolerance = if (willPlay && player.playWhenReady) PLAYBACK_POSITION_TOLERANCE_MS else POSITION_TOLERANCE_MS
        
        if (posDiff > tolerance) {
            Timber.tag(TAG).d("Applying pending sync: seeking ${player.currentPosition} -> $targetPos (diff ${posDiff}ms > ${tolerance}ms)")
            connection.seekTo(targetPos)
        } else {
            Timber.tag(TAG).d("Applying pending sync: skipping seek (diff ${posDiff}ms < ${tolerance}ms)")
        }

        // Apply play/pause state only if it needs to change
        if (willPlay && !player.playWhenReady) {
            Timber.tag(TAG).d("Applying pending sync: starting playback")
            connection.play()
        } else if (!willPlay && player.playWhenReady) {
            Timber.tag(TAG).d("Applying pending sync: pausing playback")
            connection.pause()
        }

        scope.launch {
            delay(200)
            isSyncing = false
        }

        bufferingTrackId = null
        pendingSyncState = null
        bufferCompleteReceivedForTrack = null
    }

    private fun handlePlaybackSync(action: PlaybackActionPayload) {
        val connection = playerConnection
        if (connection == null) {
            Timber.tag(TAG).w("Cannot sync playback - no player connection")
            return
        }
        val player = connection.player
        
        Timber.tag(TAG).d("Handling playback sync: ${action.action}, position: ${action.position}")

        isSyncing = true

        try {
            when (action.action) {
                PlaybackActions.PLAY -> {
                    val basePos = action.position ?: 0L
                    val now = System.currentTimeMillis()
                    val transitLatency = action.serverTime?.let { serverTime ->
                        (now - serverTime).coerceIn(0L, 3000L)
                    } ?: 0L
                    val adjustedPos = basePos + transitLatency

                    Timber.tag(TAG).d("Guest: PLAY at position $adjustedPos (base: $basePos, transit: ${transitLatency}ms), currently playing=${player.playWhenReady}")

                    if (bufferingTrackId != null) {
                        pendingSyncState = (pendingSyncState ?: SyncStatePayload(
                            currentTrack = roomState.value?.currentTrack,
                            isPlaying = true,
                            position = adjustedPos,
                            lastUpdate = now
                        )).copy(
                            isPlaying = true,
                            position = adjustedPos,
                            lastUpdate = now
                        )
                        applyPendingSyncIfReady()
                        return
                    }

                    val posDiff = player.currentPosition - adjustedPos // positive = guest ahead, negative = guest behind
                    val absPosDiff = kotlin.math.abs(posDiff)
                    val alreadyPlaying = player.playWhenReady

                    if (alreadyPlaying) {
                        if (absPosDiff > 1200L) {
                            // Large drift: reset playback speed and hard seek directly to exact host position
                            connection.setPlaybackSpeed(1.0f)
                            Timber.tag(TAG).d("Guest: PLAY seeking during playback ${player.currentPosition} -> $adjustedPos (diff ${absPosDiff}ms > 1200ms)")
                            connection.seekTo(adjustedPos)
                        } else if (absPosDiff > 50L) {
                            // Phase-lock micro-adjustment: pitch-preserved smooth clock catch-up without audio cutouts
                            if (posDiff < 0) {
                                // Guest is behind host -> speed up slightly (1.04x) to catch up seamlessly
                                connection.setPlaybackSpeed(1.04f)
                                Timber.tag(TAG).d("Guest: micro-speed up 1.04x to catch up (${absPosDiff}ms behind)")
                            } else {
                                // Guest is ahead of host -> slow down slightly (0.96x) to let host catch up
                                connection.setPlaybackSpeed(0.96f)
                                Timber.tag(TAG).d("Guest: micro-speed down 0.96x to align (${absPosDiff}ms ahead)")
                            }
                        } else {
                            // Tight synchronization (within 50ms): keep standard speed
                            if (connection.getPlaybackSpeed() != 1.0f) {
                                connection.setPlaybackSpeed(1.0f)
                            }
                            Timber.tag(TAG).d("Guest: in tight sync (< 50ms diff: ${absPosDiff}ms)")
                        }
                    } else {
                        // When paused/stopped: seek immediately and start playback
                        connection.setPlaybackSpeed(1.0f)
                        if (absPosDiff > 200L) {
                            connection.seekTo(adjustedPos)
                        }
                        Timber.tag(TAG).d("Guest: Starting playback at $adjustedPos")
                        connection.play()
                    }
                    lastSyncActionTime = now
                }
                
                PlaybackActions.PAUSE -> {
                    connection.setPlaybackSpeed(1.0f)
                    val pos = action.position ?: 0L
                    val now = System.currentTimeMillis()
                    
                    Timber.tag(TAG).d("Guest: PAUSE at position $pos, currently playing=${player.playWhenReady}")

                    if (bufferingTrackId != null) {
                        pendingSyncState = (pendingSyncState ?: SyncStatePayload(
                            currentTrack = roomState.value?.currentTrack,
                            isPlaying = false,
                            position = pos,
                            lastUpdate = now
                        )).copy(
                            isPlaying = false,
                            position = pos,
                            lastUpdate = now
                        )
                        applyPendingSyncIfReady()
                        return
                    }

                    val posDiff = kotlin.math.abs(player.currentPosition - pos)
                    val alreadyPaused = !player.playWhenReady
                    
                    if (alreadyPaused && posDiff < 200L && (now - lastSyncActionTime) < SYNC_DEBOUNCE_THRESHOLD_MS) {
                        Timber.tag(TAG).d("Guest: PAUSE debounced - already paused and in sync")
                        return
                    }

                    // Pause playback first
                    if (player.playWhenReady) {
                        Timber.tag(TAG).d("Guest: Pausing playback")
                        connection.pause()
                    }
                    
                    // Seek if position difference is significant
                    if (posDiff > 200L) {
                        Timber.tag(TAG).d("Guest: PAUSE seeking ${player.currentPosition} -> $pos (diff ${posDiff}ms)")
                        connection.seekTo(pos)
                    }
                    lastSyncActionTime = now
                }

                PlaybackActions.SEEK -> {
                    connection.setPlaybackSpeed(1.0f)
                    val basePos = action.position ?: 0L
                    val now = System.currentTimeMillis()
                    val transitLatency = action.serverTime?.let { serverTime ->
                        (now - serverTime).coerceIn(0L, 2000L)
                    } ?: 0L
                    val targetPos = if (player.playWhenReady) basePos + transitLatency else basePos
                    
                    Timber.tag(TAG).d("Guest: SEEK to $targetPos from ${player.currentPosition}")
                    connection.seekTo(targetPos)
                    lastSyncActionTime = now
                }
                
                PlaybackActions.CHANGE_TRACK -> {
                    action.trackInfo?.let { track ->
                        Timber.tag(TAG).d("Guest: CHANGE_TRACK to ${track.title}, queue size=${action.queue?.size}")
                        
                        lastSyncActionTime = 0L
                        _guestTrackChanged.value = track.id
                        val shouldPlay = roomState.value?.isPlaying != false
                        
                        val effectiveQueue = if (action.queue != null && action.queue.isNotEmpty()) {
                            action.queue
                        } else {
                            listOf(track)
                        }
                        
                        applyPlaybackState(
                            currentTrack = track,
                            isPlaying = shouldPlay,
                            position = 0,
                            queue = effectiveQueue,
                            queueTitle = action.queueTitle,
                            bypassBuffer = true // Skip room buffering, play immediately
                        )
                    }
                }
                
                PlaybackActions.SKIP_NEXT -> {
                    Timber.tag(TAG).d("Guest: SKIP_NEXT")
                    connection.allowInternalSync = true
                    connection.seekToNext()
                    connection.allowInternalSync = false
                }

                PlaybackActions.SKIP_PREV -> {
                    Timber.tag(TAG).d("Guest: SKIP_PREV")
                    connection.allowInternalSync = true
                    connection.seekToPrevious()
                    connection.allowInternalSync = false
                }

                PlaybackActions.QUEUE_ADD -> {
                    val track = action.trackInfo
                    if (track == null) {
                        Timber.tag(TAG).w("QUEUE_ADD missing trackInfo")
                    } else {
                        Timber.tag(TAG).d("Guest: QUEUE_ADD ${track.title}, insertNext=${action.insertNext == true}")
                        val mediaItem = track.toMediaMetadata().toMediaItem()
                        connection.allowInternalSync = true
                        connection.addTrackToQueue(mediaItem, insertNext = action.insertNext == true)
                        connection.allowInternalSync = false
                    }
                }

                PlaybackActions.QUEUE_REMOVE -> {
                    val removeId = action.trackId
                    if (removeId.isNullOrEmpty()) {
                        Timber.tag(TAG).w("QUEUE_REMOVE missing trackId")
                    } else {
                        connection.allowInternalSync = true
                        connection.removeTrackFromQueue(removeId)
                        val startIndex = player.currentMediaItemIndex + 1
                        var removeIndex = -1
                        val total = player.mediaItemCount
                        for (i in startIndex until total) {
                            val id = player.getMediaItemAt(i).mediaId
                            if (id == removeId) { removeIndex = i; break }
                        }
                        if (removeIndex >= 0) {
                            Timber.tag(TAG).d("Guest: QUEUE_REMOVE index=$removeIndex id=$removeId")
                            player.removeMediaItem(removeIndex)
                        } else {
                            Timber.tag(TAG).w("QUEUE_REMOVE id not found in queue: $removeId")
                        }
                        connection.allowInternalSync = false
                    }
                }

                PlaybackActions.QUEUE_CLEAR -> {
                    connection.allowInternalSync = true
                    connection.clearQueue()
                    val currentIndex = player.currentMediaItemIndex
                    val count = player.mediaItemCount
                    val itemsAfter = count - (currentIndex + 1)
                    if (itemsAfter > 0) {
                        Timber.tag(TAG).d("Guest: QUEUE_CLEAR removing $itemsAfter items after current")
                        player.removeMediaItems(currentIndex + 1, count - (currentIndex + 1))
                    }
                    connection.allowInternalSync = false
                }

                PlaybackActions.SET_VOLUME -> {
                    applyHostVolumeIfNeeded(action.volume)
                }

                PlaybackActions.SYNC_QUEUE -> {
                    val queue = action.queue
                    val queueTitle = action.queueTitle
                    if (queue != null) {
                        Timber.tag(TAG).d("Guest: SYNC_QUEUE size=${queue.size}")
                        activeSyncJob?.cancel()
                        
                        scope.launch(Dispatchers.Main) {
                            if (playerConnection !== connection) return@launch
                            val player = connection.player
                            
                            val mediaItems = queue.map { track ->
                                track.toMediaMetadata().toMediaItem()
                            }
                            
                            val currentId = player.currentMediaItem?.mediaId
                            var newIndex = -1
                            if (currentId != null) {
                                newIndex = mediaItems.indexOfFirst { it.mediaId == currentId }
                            }
                            val targetIndex = if (newIndex != -1) newIndex else 0
                            val currentPos = player.currentPosition
                            val wasPlaying = player.isPlaying
                            
                            connection.allowInternalSync = true
                            connection.syncQueue(mediaItems, targetIndex)
                            if (newIndex != -1) {
                                player.setMediaItems(mediaItems, newIndex, currentPos)
                            } else {
                                player.setMediaItems(mediaItems)
                            }
                            connection.allowInternalSync = false

                            if (wasPlaying && !player.isPlaying) {
                                connection.play()
                            }
                            
                            try {
                                connection.service.queueTitle = queueTitle
                            } catch (e: Exception) {
                                Timber.tag(TAG).e(e, "Failed to set queue title during SYNC_QUEUE")
                            }
                        }
                    }
                }
            }
        } finally {
            // Minimal delay to prevent feedback loops
            scope.launch {
                delay(200)
                isSyncing = false
            }
        }
    }
    
    private fun handleSyncState(state: SyncStatePayload) {
        val now = System.currentTimeMillis()
        val adjustedPos = if (state.isPlaying) {
            state.position + kotlin.math.max(0L, now - state.lastUpdate)
        } else {
            state.position
        }

        Timber.tag(TAG).d("handleSyncState: playing=${state.isPlaying}, pos=${state.position} -> adj=$adjustedPos, track=${state.currentTrack?.id}")
        
        applyPlaybackState(
            currentTrack = state.currentTrack,
            isPlaying = state.isPlaying,
            position = adjustedPos,
            queue = state.queue,
            bypassBuffer = true  // Manual sync: bypass buffer
        )
        applyHostVolumeIfNeeded(state.volume)
    }

    private fun applyPlaybackState(
        currentTrack: TrackInfo?,
        isPlaying: Boolean,
        position: Long,
        queue: List<TrackInfo>?,
        queueTitle: String? = null,  // New param
        bypassBuffer: Boolean = false
    ) {
        val connection = playerConnection
        if (connection == null) {
            Timber.tag(TAG).w("Cannot apply playback state - no player")
            return
        }
        val player = connection.player

        Timber.tag(TAG).d("Applying playback state: track=${currentTrack?.id}, pos=$position, queue=${queue?.size}, bypassBuffer=$bypassBuffer")

        // Cancel any pending sync job
        activeSyncJob?.cancel()

        // If no track, just pause and clear/set queue
        if (currentTrack == null) {
            Timber.tag(TAG).d("No track in state, pausing")
            val generation = ++currentTrackGeneration
            scope.launch(Dispatchers.Main) {
                // Verify we're still on the same track generation (no newer track change arrived)
                if (currentTrackGeneration != generation) {
                    Timber.tag(TAG).d("Skipping stale track generation: $generation vs current $currentTrackGeneration")
                    return@launch
                }
                
                if (playerConnection !== connection) return@launch
                isSyncing = true
                connection.allowInternalSync = true
                if (queue != null && queue.isNotEmpty()) {
                    val mediaItems = queue.map { it.toMediaMetadata().toMediaItem() }
                    connection.syncQueue(mediaItems, 0)
                    player.setMediaItems(mediaItems)
                } else if (queue != null) {
                    connection.clearQueue()
                    player.clearMediaItems()
                }
                connection.pause()
                try {
                    connection.service.queueTitle = queueTitle
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to set queue title for empty state")
                }
                connection.allowInternalSync = false
                isSyncing = false
            }
            return
        }

        bufferingTrackId = currentTrack.id
        val generation = ++currentTrackGeneration
        
        scope.launch(Dispatchers.Main) {
            // Verify we're still on the same track generation (no newer track change arrived)
            if (currentTrackGeneration != generation) {
                Timber.tag(TAG).d("Skipping stale track generation: $generation vs current $currentTrackGeneration (track ${currentTrack.id})")
                return@launch
            }
            
            if (playerConnection !== connection) return@launch
            isSyncing = true
            connection.allowInternalSync = true

            try {
                // Re-verify generation before applying media items (critical section)
                if (currentTrackGeneration != generation) {
                    Timber.tag(TAG).d("Stale generation detected before setMediaItems: $generation vs $currentTrackGeneration")
                    return@launch
                }
                
                // Apply queue/media (same)
                if (queue != null && queue.isNotEmpty()) {
                    val mediaItems = queue.map { it.toMediaMetadata().toMediaItem() }
                    
                    // Find index of current track (match full id or clean id)
                    val currentCleanId = currentTrack.id.split("/").lastOrNull() ?: currentTrack.id
                    var startIndex = mediaItems.indexOfFirst {
                        val itemCleanId = it.mediaId.split("/").lastOrNull() ?: it.mediaId
                        itemCleanId == currentCleanId || it.mediaId == currentTrack.id
                    }
                    if (startIndex == -1) {
                        Timber.tag(TAG).w("Current track ${currentTrack.id} not found in queue, prepending")
                        val singleItem = currentTrack.toMediaMetadata().toMediaItem()
                        val combinedItems = listOf(singleItem) + mediaItems
                        connection.syncQueue(combinedItems, 0)
                        player.setMediaItems(combinedItems, 0, position)
                    } else {
                        connection.syncQueue(mediaItems, startIndex)
                        player.setMediaItems(mediaItems, startIndex, position)
                    }
                } else {
                    Timber.tag(TAG).d("No queue in state, loading single track")
                    val item = currentTrack.toMediaMetadata().toMediaItem()
                    connection.syncQueue(listOf(item), 0)
                    player.setMediaItems(listOf(item), 0, position)
                }
                
                // CRITICAL: Must call prepare() so ExoPlayer starts buffering, otherwise
                // it stays in STATE_IDLE and our bypassBuffer loop will timeout after 5 seconds.
                player.prepare()
                
                connection.seekTo(position)  // Always seek immediately to target pos

                // Sync queue title
                try {
                    connection.service.queueTitle = queueTitle ?: "Listen Together"
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to set queue title during applyPlaybackState")
                }
                
                if (bypassBuffer) {
                    // Immediate sync: apply play/pause immediately without artificial polling delay
                    val pending = pendingSyncState
                    val finalIsPlaying = pending?.isPlaying ?: isPlaying
                    val finalPos = pending?.position ?: position
                    
                    Timber.tag(TAG).d("Bypass buffer: immediately applying play=$finalIsPlaying at pos=$finalPos")
                    player.seekTo(finalPos)
                    if (finalIsPlaying) {
                        connection.play()
                        Timber.tag(TAG).d("Bypass: PLAY issued")
                    } else {
                        connection.pause()
                        Timber.tag(TAG).d("Bypass: PAUSE issued")
                    }
                    
                    // Clear sync state
                    pendingSyncState = null
                    bufferingTrackId = null
                    bufferCompleteReceivedForTrack = null
                } else {
                    // Normal sync: pause, store pending, send buffer_ready
                    connection.pause()
                    pendingSyncState = SyncStatePayload(
                        currentTrack = currentTrack,
                        isPlaying = isPlaying,
                        position = position,
                        lastUpdate = System.currentTimeMillis()
                    )
                    applyPendingSyncIfReady()
                    client.sendBufferReady(currentTrack.id)
                }
                
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error applying playback state")
            } finally {
                connection.allowInternalSync = false
                delay(200)
                isSyncing = false
            }
        }
    }

    private fun syncToTrack(track: TrackInfo, shouldPlay: Boolean, position: Long) {
        Timber.tag(TAG).d("syncToTrack: ${track.title}, play: $shouldPlay, pos: $position")

        // Track which buffer-complete we expect for this load
        bufferingTrackId = track.id
        val generation = currentTrackGeneration
        
        activeSyncJob?.cancel()
        activeSyncJob = scope.launch(Dispatchers.IO) {
            try {
                // Check if a newer track change arrived - skip this load if stale
                if (currentTrackGeneration != generation) {
                    Timber.tag(TAG).d("Skipping stale syncToTrack for ${track.id} (generation $generation vs $currentTrackGeneration)")
                    isSyncing = false
                    return@launch
                }
                
                // Use YouTube API to play the track by ID
                YouTube.queue(listOf(track.id)).onSuccess { queue ->
                    Timber.tag(TAG).d("Got queue for track ${track.id}")
                    launch(Dispatchers.Main) {
                        // Final generation check before applying changes
                        if (currentTrackGeneration != generation) {
                            Timber.tag(TAG).d("Skipping stale track application for ${track.id} (generation $generation vs $currentTrackGeneration)")
                            isSyncing = false
                            return@launch
                        }
                        
                        val connection = playerConnection ?: run {
                            isSyncing = false
                            return@launch
                        }
                        if (playerConnection !== connection) {
                            isSyncing = false
                            return@launch
                        }
                        isSyncing = true
                        // Allow internal sync to bypass playback blocking for guests
                        connection.allowInternalSync = true
                        connection.playQueue(
                            YouTubeQueue(
                                endpoint = WatchEndpoint(videoId = track.id),
                                preloadItem = queue.firstOrNull()?.toMediaMetadata()
                            )
                        )
                        try {
                            connection.service.queueTitle = "Listen Together" // Set default title
                        } catch (e: Exception) {
                            Timber.tag(TAG).e(e, "Failed to set queue title")
                        }
                        connection.allowInternalSync = false
                        
                        // Store pending sync (guest will apply seek + play/pause after BufferComplete)
                        pendingSyncState = SyncStatePayload(
                            currentTrack = track,
                            isPlaying = shouldPlay,
                            position = position,
                            lastUpdate = System.currentTimeMillis()
                        )

                        if (shouldPlay) {
                            connection.play()
                        } else {
                            connection.pause()
                        }

                        // Apply immediately if buffer-complete already arrived
                        applyPendingSyncIfReady()

                        // Signal we're ready to play
                        client.sendBufferReady(track.id)
                        Timber.tag(TAG).d("Sent buffer ready for ${track.id}, pending sync stored: pos=$position, play=$shouldPlay")

                        // Minimal delay before accepting sync commands
                        delay(100)
                        isSyncing = false
                    }
                }.onFailure { e ->
                    Timber.tag(TAG).e(e, "Failed to load track ${track.id}")
                    playerConnection?.allowInternalSync = false
                    isSyncing = false
                }
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Error syncing to track")
                playerConnection?.allowInternalSync = false
                isSyncing = false
            }
        }
    }

    // Public API for host actions

    /**
     * Connect to the Listen Together server
     */
    fun connect() {
        Timber.tag(TAG).d("Connecting to server")
        client.connect()
    }

    /**
     * Disconnect from the server
     */
    fun disconnect() {
        Timber.tag(TAG).d("Disconnecting from server")
        cleanup()
        client.disconnect()
    }

    /**
     * Create a new room
     */
    fun createRoom(username: String) {
        Timber.tag(TAG).d("Creating room with username: $username")
        client.createRoom(username)
    }

    /**
     * Join an existing room
     */
    fun joinRoom(roomCode: String, username: String) {
        Timber.tag(TAG).d("Joining room $roomCode as $username")
        client.joinRoom(roomCode, username)
    }

    /**
     * Leave the current room
     */
    fun leaveRoom() {
        Timber.tag(TAG).d("Leaving room")
        cleanup()
        client.leaveRoom()
    }

    /**
     * Approve a join request
     */
    fun approveJoin(userId: String) = client.approveJoin(userId)

    /**
     * Reject a join request
     */
    fun rejectJoin(userId: String, reason: String? = null) = client.rejectJoin(userId, reason)

    /**
     * Kick a user
     */
    fun kickUser(userId: String, reason: String? = null) = client.kickUser(userId, reason)

    /**
     * Block a user permanently (internal list)
     */
    fun blockUser(username: String) = client.blockUser(username)

    /**
     * Unblock a previously blocked user
     */
    fun unblockUser(username: String) = client.unblockUser(username)

    /**
     * Get all currently blocked usernames
     */
    fun getBlockedUsernames(): Set<String> = blockedUsernames.value

    /**
     * Transfer host role to another user
     */
    fun transferHost(newHostId: String) = client.transferHost(newHostId)

    /**
     * Send track change (host only) - called when host changes track
     */
    fun sendTrackChange(metadata: MediaMetadata) {
        if (!isHost || isSyncing) return
        sendTrackChangeInternal(metadata)
    }
    
    /**
     * Internal track change - bypasses isSyncing check for initial state sync
     */
    private fun sendTrackChangeInternal(metadata: MediaMetadata) {
        if (!isHost) return
        
        // Use a default duration of 3 minutes if duration is 0 or negative
        val durationMs = if (metadata.duration > 0) metadata.duration.toLong() * 1000 else 180000L
        
        val trackInfo = TrackInfo(
            id = metadata.id,
            title = metadata.title,
            artist = metadata.artists.joinToString(", ") { it.name },
            album = metadata.album?.title,
            duration = durationMs,
            thumbnail = metadata.thumbnailUrl,
            suggestedBy = metadata.suggestedBy
        )
        
        Timber.tag(TAG).d("Sending track change: ${trackInfo.title}, duration: $durationMs")
        
        // Also grab current queue to send along with track change
        val currentQueue = try {
            playerConnection?.queueWindows?.value?.map { it.toTrackInfo() }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to get current queue")
            null
        }
        val currentTitle = try {
            playerConnection?.queueTitle?.value
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "Failed to get current title")
            null
        }
        
        client.sendPlaybackAction(
            PlaybackActions.CHANGE_TRACK,
            queueTitle = currentTitle,
            trackInfo = trackInfo,
            queue = currentQueue
        )
    }

    private fun startQueueSyncObservation() {
        if (queueObserverJob?.isActive == true) return
    
        Timber.tag(TAG).d("Starting queue sync observation")
        queueObserverJob = scope.launch {
            playerConnection?.queueWindows
                ?.map { windows ->
                    windows.map { it.toTrackInfo() }
                }
                ?.distinctUntilChanged()
                ?.collectLatest { tracks ->
                    if (!isHost || !isInRoom || isSyncing) return@collectLatest
                
                    delay(50) // Immediate debounce for real-time queue synchronization
                
                    Timber.tag(TAG).d("Sending SYNC_QUEUE with ${tracks.size} items")
                    val queueTitle = try {
                        playerConnection?.queueTitle?.value
                    } catch (e: Exception) {
                        Timber.tag(TAG).e(e, "Failed to get queue title")
                        null
                    }
                    client.sendPlaybackAction(
                        PlaybackActions.SYNC_QUEUE,
                        queueTitle = queueTitle,
                        queue = tracks,
                        serverTime = System.currentTimeMillis()
                    )
                }
        }
    }

    private fun startVolumeSyncObservation() {
        if (volumeObserverJob?.isActive == true) return

        Timber.tag(TAG).d("Starting volume sync observation")
        volumeObserverJob = scope.launch {
            playerConnection?.service?.playerVolume
                ?.collectLatest { volume ->
                    if (!isHost || !isInRoom || !syncHostVolumeEnabled.value) return@collectLatest

                    val normalized = volume.coerceIn(0f, 1f)
                    val last = lastSyncedVolume
                    if (last != null && kotlin.math.abs(last - normalized) < 0.01f) return@collectLatest

                    lastSyncedVolume = normalized
                    client.sendPlaybackAction(PlaybackActions.SET_VOLUME, volume = normalized)
                }
        }
    }

    private fun stopVolumeSyncObservation() {
        volumeObserverJob?.cancel()
        volumeObserverJob = null
        lastSyncedVolume = null
    }

    private fun MediaItem.toTrackInfo(): TrackInfo {
        val cleanId = mediaId.split("/").lastOrNull() ?: mediaId
        val md = this.metadata
        val durationMs = if ((md?.duration ?: 0) > 0) {
            md!!.duration.toLong() * 1000
        } else {
            val dur = mediaMetadata.extras?.getLong("durationMs", 0L) ?: 0L
            if (dur > 0) dur else 180000L
        }
        val titleStr = md?.title?.takeIf { it.isNotBlank() }
            ?: mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
            ?: mediaMetadata.displayTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "Track $cleanId"
        val artistStr = md?.artists?.joinToString(", ") { it.name }?.takeIf { it.isNotBlank() }
            ?: mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
            ?: mediaMetadata.subtitle?.toString()?.takeIf { it.isNotBlank() }
            ?: "Unknown Artist"
        val albumStr = md?.album?.title ?: mediaMetadata.albumTitle?.toString()
        val thumbStr = md?.thumbnailUrl ?: mediaMetadata.artworkUri?.toString() ?: mediaMetadata.extras?.getString("artwork_uri")

        return TrackInfo(
            id = cleanId,
            title = titleStr,
            artist = artistStr,
            album = albumStr,
            duration = durationMs,
            thumbnail = thumbStr,
            suggestedBy = md?.suggestedBy
        )
    }

    private fun stopQueueSyncObservation() {
        queueObserverJob?.cancel()
        queueObserverJob = null
    }

    private fun TrackInfo.toMediaMetadata(): MediaMetadata {
        return MediaMetadata(
            id = id,
            title = title,
            artists = listOf(Artist(id = "", name = artist)),
            album = if (album != null) Album(id = "", title = album) else null,
            duration = (duration / 1000).toInt(),
            thumbnailUrl = thumbnail,
            suggestedBy = suggestedBy
        )
    }

    /**
     * Request sync state from server (for guests to re-sync)
     * Call this when a guest presses play/pause to sync with host
     */
    fun requestSync() {
        if (!isInRoom || isHost) {
            Timber.tag(TAG).d("requestSync: not applicable (isInRoom=$isInRoom, isHost=$isHost)")
            return
        }
        Timber.tag(TAG).d("Requesting sync from server")
        client.requestSync()
    }

    /**
     * Clear logs
     */
    fun clearLogs() = client.clearLogs()

    // Suggestions API

    /**
     * Suggest the given track to the host (guest only)
     */
    fun suggestTrack(track: TrackInfo) = client.suggestTrack(track)

    /**
     * Approve a suggestion (host only)
     */
    fun approveSuggestion(suggestionId: String) {
        if (!isHost) return
        // Send approval; server will insert-next and broadcast once
        client.approveSuggestion(suggestionId)
    }

    /**
     * Reject a suggestion (host only)
     */
    fun rejectSuggestion(suggestionId: String, reason: String? = null) = client.rejectSuggestion(suggestionId, reason)
    
    /**
     * Force reconnection to server (for manual recovery)
     */
    fun forceReconnect() {
        Timber.tag(TAG).d("Forcing reconnection")
        client.forceReconnect()
    }
    
    /**
     * Get persisted room code if available
     */
    fun getPersistedRoomCode(): String? = client.getPersistedRoomCode()
    
    /**
     * Get current session age
     */
    fun getSessionAge(): Long = client.getSessionAge()

    // Heartbeat timer
    private var heartbeatJob: Job? = null

    private fun startHeartbeat() {
        if (heartbeatJob?.isActive == true) return
        heartbeatJob = scope.launch {
            while (heartbeatJob?.isActive == true && isInRoom && isHost) {
                delay(5000L) // 5 seconds for tight continuous drift synchronization
                playerConnection?.player?.let { player ->
                    if (player.playWhenReady && player.playbackState == Player.STATE_READY) {
                        val pos = player.currentPosition
                        Timber.tag(TAG).d("Host heartbeat: sending PLAY at pos $pos")
                        client.sendPlaybackAction(
                            PlaybackActions.PLAY,
                            position = pos,
                            serverTime = System.currentTimeMillis()
                        )
                    }
                }
            }
        }
        Timber.tag(TAG).d("Host heartbeat started (5s interval)")
    }

    private fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        Timber.tag(TAG).d("Host heartbeat stopped")
    }

    /**
     * Add track to shared room queue in real-time.
     * Both hosts and guests can add tracks. Hosts sync directly to all guests.
     * Guests dispatch real-time QUEUE_ADD and suggestion to host.
     */
    fun addTrackToSharedQueue(track: Track, insertNext: Boolean = false) {
        val durationMs = if (track.durationMs > 0L) track.durationMs else 180000L
        val trackInfo = TrackInfo(
            id = track.id,
            title = track.title,
            artist = track.artist.ifEmpty { "Unknown Artist" },
            album = if (track.album.isNotEmpty()) track.album else null,
            duration = durationMs,
            thumbnail = track.albumImageUrl,
            suggestedBy = client.userId.value
        )
        addTrackToSharedQueue(trackInfo, insertNext)
    }

    /**
     * Add trackInfo to shared room queue in real-time.
     */
    fun addTrackToSharedQueue(trackInfo: TrackInfo, insertNext: Boolean = false) {
        if (!isInRoom) return
        val now = System.currentTimeMillis()
        if (isHost) {
            val mediaItem = trackInfo.toMediaMetadata().toMediaItem()
            playerConnection?.addTrackToQueue(mediaItem, insertNext)
            client.sendPlaybackAction(
                PlaybackActions.QUEUE_ADD,
                trackInfo = trackInfo,
                insertNext = insertNext,
                serverTime = now
            )
        } else {
            // Guest sends auto-approved suggestion and QUEUE_ADD playback action
            client.suggestTrack(trackInfo)
            client.sendPlaybackAction(
                PlaybackActions.QUEUE_ADD,
                trackInfo = trackInfo,
                insertNext = insertNext,
                serverTime = now
            )
        }
    }

    /**
     * Send a chat message to the room
     */
    fun sendChatMessage(message: String, replyTo: RepliedMessage? = null) {
        if (message.isBlank()) return
        client.sendChatMessage(message, replyTo)
    }
}
