package com.vibevault.app.ui.screens.playlist

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil.Coil
import coil.request.ImageRequest
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.local.entity.PlaylistEntity
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import com.vibevault.app.player.media.StreamResolver
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import android.util.Log
import javax.inject.Inject

private const val LOAD_ATTEMPTS = 4
private const val FIRST_RETRY_DELAY_MS = 1_000L
private const val WARM_UP_TRACKS = 3
private const val ROW_ARTWORK_PX = 144
private const val LOAD_ERROR = "Couldn't load this playlist. Check your connection and try again."

@HiltViewModel
class PlaylistViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val sessionManager: SessionManager,
    private val streamResolver: StreamResolver,
    @ApplicationContext private val context: Context,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val playlistId: String = checkNotNull(savedStateHandle["playlistId"])

    private val _playlist = MutableStateFlow<PlaylistEntity?>(null)
    val playlist: StateFlow<PlaylistEntity?> = _playlist.asStateFlow()

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks.asStateFlow()

    val userPlaylists: StateFlow<List<PlaylistEntity>> = musicRepository.getPlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private var loadJob: Job? = null
    private var warmedTrackIds = emptyList<String>()

    init {
        loadPlaylist()
    }

    fun retryLoad() = loadPlaylist()

    private fun loadPlaylist() {
        loadJob?.cancel()
        _errorMessage.value = null
        _isLoading.value = _tracks.value.isEmpty()
        loadJob = viewModelScope.launch {
            val localPlaylist = if (playlistId.startsWith("album:")) null else musicRepository.getPlaylist(playlistId)
            if (localPlaylist != null) {
                _playlist.value = localPlaylist
                // Trigger background remote delta check without blocking cached Room stream
                launch { musicRepository.syncRemotePlaylistInBackground(playlistId) }
                musicRepository.getPlaylistTracks(playlistId)
                    .distinctUntilChanged()
                    .collect { localTracks ->
                        showTracks(localTracks)
                        _isLoading.value = false
                    }
                return@launch
            }

            seedHeader()?.let { _playlist.value = it }

            // Observe Room continuously so cached items render at 0ms and updates diff cleanly
            launch {
                musicRepository.observeCachedPlaylistMeta(playlistId).collect { cachedMeta ->
                    if (cachedMeta != null) _playlist.value = cachedMeta
                }
            }
            launch {
                musicRepository.observeCachedPlaylistTracks(playlistId).collect { cachedTracks ->
                    if (cachedTracks.isNotEmpty()) showTracks(cachedTracks)
                }
            }
            syncWithRetries()
        }
    }

    private suspend fun seedHeader(): PlaylistEntity? {
        if (playlistId.startsWith("album:")) {
            val data = playlistId.removePrefix("album:").split("::")
            return PlaylistEntity(
                id = playlistId,
                title = data[0],
                ownerName = data.getOrNull(1).orEmpty().ifBlank { "Album" },
                createdAt = 0L,
                trackCount = 0,
                coverUrl = null
            )
        }
        val sp = musicRepository.getUserSpotifyPlaylists().first().find { it.id == playlistId } ?: return null
        return PlaylistEntity(
            id = sp.id,
            title = sp.title,
            ownerName = sp.ownerName ?: "Spotify",
            createdAt = 0L,
            trackCount = sp.trackCount,
            coverUrl = sp.coverUrl?.takeIf { it.isNotBlank() }
        )
    }

    /** The sync reports nothing, so its result is read back from Room; cached tracks always count as success. */
    private suspend fun syncWithRetries() {
        var retryDelayMs = FIRST_RETRY_DELAY_MS
        repeat(LOAD_ATTEMPTS) { attempt ->
            if (attempt > 0) {
                delay(retryDelayMs)
                retryDelayMs *= 2
            }
            if (!playlistId.startsWith("album:") && _tracks.value.isEmpty()) {
                // Warms Room from the legacy/Spotify cache
                showTracks(musicRepository.getSpotifyPlaylistTracks(playlistId))
            }
            musicRepository.syncRemotePlaylistInBackground(playlistId)

            showTracks(musicRepository.observeCachedPlaylistTracks(playlistId).first().ifEmpty { _tracks.value })
            val knownEmpty = musicRepository.observeCachedPlaylistMeta(playlistId).first()?.trackCount == 0
            if (_tracks.value.isNotEmpty() || knownEmpty) {
                _isLoading.value = false
                return
            }
        }
        _isLoading.value = false
        _errorMessage.value = LOAD_ERROR
    }

    private fun showTracks(tracks: List<Track>) {
        _tracks.value = tracks
        if (tracks.isEmpty()) return
        _isLoading.value = false
        _errorMessage.value = null
        warmUp(tracks.take(WARM_UP_TRACKS))
    }

    /** Resolves the tracks most likely to be tapped first and loads their row artwork. */
    private fun warmUp(top: List<Track>) {
        val ids = top.map { it.id }
        if (ids == warmedTrackIds) return
        warmedTrackIds = ids
        top.forEach { track ->
            streamResolver.preResolve(track.id, track.title, track.artist, track.durationMs)
            if (!track.albumImageUrl.isNullOrBlank()) {
                Coil.imageLoader(context).enqueue(
                    ImageRequest.Builder(context).data(track.albumImageUrl).size(ROW_ARTWORK_PX).build()
                )
            }
        }
    }

    fun renamePlaylist(newName: String) {
        viewModelScope.launch {
            musicRepository.renamePlaylist(playlistId, newName)
            loadPlaylist()
        }
    }

    fun updatePlaylistCover(coverUrl: String) {
        viewModelScope.launch {
            musicRepository.updatePlaylistCover(playlistId, coverUrl)
            loadPlaylist()
        }
    }

    fun deletePlaylist(onDeleted: () -> Unit) {
        viewModelScope.launch {
            musicRepository.deletePlaylist(playlistId)
            onDeleted()
        }
    }

    fun removeTrack(trackId: String) {
        viewModelScope.launch {
            musicRepository.removeTrackFromPlaylist(playlistId, trackId)
        }
    }

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    fun refreshPlaylist() {
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                // Check if this is a Spotify playlist (not local, not album)
                if (!playlistId.startsWith("album:")) {
                    val localPlaylist = musicRepository.getPlaylist(playlistId)
                    if (localPlaylist != null) {
                        musicRepository.syncRemotePlaylistInBackground(playlistId)
                        showTracks(musicRepository.getPlaylistTracks(playlistId).first())
                    } else {
                        // Spotify playlist - instantly fetch fresh data from Supabase & sync directly with Spotify API for this playlist
                        val syncResult = musicRepository.forceRefreshSpotifyPlaylist(playlistId)
                        syncResult.onSuccess { (freshPlaylist, freshTracks) ->
                            if (freshTracks.isNotEmpty()) {
                                showTracks(freshTracks)
                            }
                            if (freshPlaylist != null) {
                                _playlist.value = PlaylistEntity(
                                    id = freshPlaylist.id,
                                    title = freshPlaylist.title,
                                    ownerName = freshPlaylist.ownerName ?: "Spotify",
                                    createdAt = 0L,
                                    trackCount = freshPlaylist.trackCount.takeIf { it > 0 } ?: freshTracks.size,
                                    coverUrl = freshPlaylist.coverUrl?.takeIf { it.isNotBlank() }
                                )
                            }
                        }.onFailure { e ->
                            Log.e("PlaylistVM", "Failed to refresh Spotify playlist $playlistId", e)
                            if (_tracks.value.isEmpty()) _errorMessage.value = LOAD_ERROR
                        }
                    }
                } else {
                    // Album - reload
                    loadPlaylist()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("PlaylistVM", "Failed to refresh playlist", e)
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun recordPlayed() {
        val p = _playlist.value ?: return
        val type = if (p.id.startsWith("album:")) "album" else "playlist"
        sessionManager.addRecentContext(p.id, type, p.title, p.coverUrl ?: "")
    }

    fun addAlbumToPlaylist(targetPlaylistId: String) {
        viewModelScope.launch {
            _tracks.value.forEach { track ->
                musicRepository.addTrackToPlaylist(targetPlaylistId, track.id)
            }
        }
    }
}
