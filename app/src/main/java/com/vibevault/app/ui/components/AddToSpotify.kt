package com.vibevault.app.ui.components

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.ownedBy
import com.vibevault.app.domain.model.Playlist
import com.vibevault.app.domain.model.PlaylistAddResult
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Asks which Spotify playlist a song goes to. Null while no Spotify account is connected: menus then leave the action out. */
val LocalAddToSpotify = compositionLocalOf<((Track) -> Unit)?> { null }

@HiltViewModel
class AddToSpotifyViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    sessionManager: SessionManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val connected = sessionManager.isSpotifyConnected

    val playlists = combine(musicRepository.getUserSpotifyPlaylists(), sessionManager.activeSpotifyAccountIdFlow) { all, account -> all.ownedBy(account) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    /** The library as it was stored by an older version does not say who owns a playlist. */
    fun load() {
        if (playlists.value.isNotEmpty() || _loading.value) return
        _loading.value = true
        viewModelScope.launch {
            try {
                musicRepository.backgroundSyncSpotifyPlaylists()
            } finally {
                _loading.value = false
            }
        }
    }

    fun add(track: Track, playlist: Playlist) {
        viewModelScope.launch {
            val result = try {
                musicRepository.addToSpotifyPlaylist(playlist.id, track)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PlaylistAddResult.FAILED
            }
            val message = when (result) {
                PlaylistAddResult.ADDED -> "Added to ${playlist.title}"
                PlaylistAddResult.ADDED_SPOTIFY_VERSION -> "Added Spotify's version to ${playlist.title}"
                PlaylistAddResult.ONLY_IN_VIBEVAULT -> "Not on Spotify, so it is in ${playlist.title} in VibeVault only"
                PlaylistAddResult.ALREADY_THERE -> "Already in ${playlist.title}"
                PlaylistAddResult.NOT_ON_SPOTIFY -> "Spotify doesn't have this song"
                PlaylistAddResult.FAILED -> "Couldn't reach Spotify. Try again."
            }
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}

/** Gives everything in [content] the "Add to Spotify playlist" action, and shows its sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToSpotifyHost(viewModel: AddToSpotifyViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    var track by remember { mutableStateOf<Track?>(null) }
    val open = remember { { chosen: Track -> track = chosen } }

    CompositionLocalProvider(LocalAddToSpotify provides open.takeIf { connected }, content = content)

    val song = track ?: return
    if (!connected) {
        track = null
        return
    }
    val playlists by viewModel.playlists.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }

    FloatingFrostedBottomSheet(onDismissRequest = { track = null }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("Add to Spotify playlist", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.semantics { heading() })
            Text(
                "${song.title} • ${song.artist}",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )
            if (playlists.isEmpty()) {
                Text(
                    if (loading) "Getting your playlists…" else "You have no playlists of your own on Spotify yet.",
                    color = Color.White.copy(alpha = 0.65f),
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
            LazyColumn {
                items(playlists, key = { it.id }) { playlist ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                track = null
                                viewModel.add(song, playlist)
                            }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AsyncImage(
                            model = playlist.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(playlist.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (playlist.trackCount > 0) {
                                Text("${playlist.trackCount} songs", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The action as a row of a song's three-dot menu; nothing while no Spotify account is connected. */
@Composable
fun AddToSpotifyMenuItem(track: Track, onClosed: () -> Unit) {
    val addToSpotify = LocalAddToSpotify.current ?: return
    DropdownMenuItem(
        text = { Text("Add to Spotify playlist") },
        onClick = {
            onClosed()
            addToSpotify(track)
        },
    )
}

/** Three-dot button for song rows without a menu of their own. */
@Composable
fun SongMenuButton(track: Track, onAddToQueue: ((Track) -> Unit)?) {
    if (onAddToQueue == null && LocalAddToSpotify.current == null) return
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        androidx.compose.material3.IconButton(onClick = { expanded = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = "Options", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FloatingFrostedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onAddToQueue != null) {
                DropdownMenuItem(
                    text = { Text("Add to queue") },
                    onClick = {
                        expanded = false
                        onAddToQueue(track)
                        Toast.makeText(context, "Added to queue", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            AddToSpotifyMenuItem(track) { expanded = false }
        }
    }
}
