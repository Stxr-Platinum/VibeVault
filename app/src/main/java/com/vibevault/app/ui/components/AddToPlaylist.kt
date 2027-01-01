package com.vibevault.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.Add
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.vibevault.app.data.local.entity.PlaylistEntity
import com.vibevault.app.R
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

/** Asks which playlist a song goes to. */
val LocalAddToPlaylist = compositionLocalOf<(Track) -> Unit> { {} }

@HiltViewModel
class AddToPlaylistViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    sessionManager: SessionManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val connected = sessionManager.isSpotifyConnected

    val ownPlaylists = musicRepository.getPlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val spotifyPlaylists = combine(musicRepository.getUserSpotifyPlaylists(), sessionManager.activeSpotifyAccountIdFlow) { all, account -> all.ownedBy(account) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    /** The library as it was stored by an older version does not say who owns a playlist. */
    fun loadSpotify() {
        if (!connected.value || spotifyPlaylists.value.isNotEmpty() || _loading.value) return
        _loading.value = true
        viewModelScope.launch {
            try {
                musicRepository.backgroundSyncSpotifyPlaylists()
            } finally {
                _loading.value = false
            }
        }
    }

    fun create(name: String) {
        viewModelScope.launch {
            val created = musicRepository.createPlaylist(name).isNotEmpty()
            say(if (created) "Playlist \"$name\" created" else "Sign in to create a playlist")
        }
    }

    fun addToOwn(track: Track, playlist: PlaylistEntity) {
        viewModelScope.launch {
            val message = try {
                if (musicRepository.isTrackInPlaylist(playlist.id, track.id)) {
                    "Already in ${playlist.title}"
                } else {
                    musicRepository.addTracksToPlaylist(playlist.id, listOf(track))
                    "Added to ${playlist.title}"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't add to ${playlist.title}. Try again."
            }
            say(message)
        }
    }

    private fun say(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    fun addToSpotify(track: Track, playlist: Playlist) {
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
            say(message)
        }
    }
}

/** Gives everything in [content] the "Add to Playlist" action, and shows its sheet: the user's own playlists and, while connected, Spotify's. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistHost(viewModel: AddToPlaylistViewModel = hiltViewModel(), content: @Composable () -> Unit) {
    var track by remember { mutableStateOf<Track?>(null) }
    val open = remember { { chosen: Track -> track = chosen } }

    CompositionLocalProvider(LocalAddToPlaylist provides open, content = content)

    val song = track ?: return
    val connected by viewModel.connected.collectAsStateWithLifecycle()
    val own by viewModel.ownPlaylists.collectAsStateWithLifecycle()
    val spotify by viewModel.spotifyPlaylists.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    LaunchedEffect(connected) { viewModel.loadSpotify() }

    FloatingFrostedBottomSheet(onDismissRequest = { track = null }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("Add to Playlist", style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.semantics { heading() })
            Text(
                "${song.title} • ${song.artist}",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.65f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
            )
            LazyColumn {
                item(key = "create") {
                    PlaylistRow("Create new playlist", subtitle = null, coverUrl = null, icon = rememberVectorPainter(Icons.Default.Add)) { naming = true }
                }
                items(own, key = { it.id }) { playlist ->
                    PlaylistRow(
                        playlist.title,
                        subtitle = listOfNotNull("Playlist", songCount(playlist.trackCount)).joinToString(" • "),
                        coverUrl = playlist.coverUrl,
                        icon = painterResource(R.drawable.queue_music),
                    ) {
                        track = null
                        viewModel.addToOwn(song, playlist)
                    }
                }
                if (connected) {
                    items(spotify, key = { "spotify:${it.id}" }) { playlist ->
                        PlaylistRow(
                            playlist.title,
                            subtitle = listOfNotNull("Spotify Playlist", songCount(playlist.trackCount)).joinToString(" • "),
                            coverUrl = playlist.coverUrl,
                            icon = painterResource(R.drawable.spotify),
                        ) {
                            track = null
                            viewModel.addToSpotify(song, playlist)
                        }
                    }
                    if (loading && spotify.isEmpty()) {
                        item(key = "loading") {
                            Text("Getting your Spotify playlists…", color = Color.White.copy(alpha = 0.65f), modifier = Modifier.padding(8.dp))
                        }
                    }
                }
            }
        }
    }

    if (naming) {
        TextFieldDialog(
            title = { Text("Create Playlist") },
            placeholder = { Text("Playlist name") },
            onDone = { viewModel.create(it.trim()) },
            isInputValid = { it.isNotBlank() },
            onDismiss = { naming = false },
        )
    }
}

private fun songCount(count: Int): String? = when {
    count <= 0 -> null
    count == 1 -> "1 song"
    else -> "$count songs"
}

@Composable
private fun PlaylistRow(title: String, subtitle: String?, coverUrl: String?, icon: Painter, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The icon shows for as long as there is no picture over it.
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White.copy(alpha = 0.7f), modifier = Modifier.size(24.dp))
            AsyncImage(model = coverUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.5f))
        }
    }
}

/** The action as a row of a song's three-dot menu. */
@Composable
fun AddToPlaylistMenuItem(track: Track, onClosed: () -> Unit) {
    val addToPlaylist = LocalAddToPlaylist.current
    DropdownMenuItem(
        text = { Text("Add to Playlist") },
        onClick = {
            onClosed()
            addToPlaylist(track)
        },
    )
}

/** Three-dot button for song rows without a menu of their own. */
@Composable
fun SongMenuButton(track: Track, onAddToQueue: ((Track) -> Unit)?) {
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
            AddToPlaylistMenuItem(track) { expanded = false }
        }
    }
}
