package com.vibevault.app.ui.screens.artist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.PlaylistItem
import com.music.innertube.pages.ArtistPage
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.domain.model.Album
import com.vibevault.app.domain.model.ArtistPlaylist
import com.vibevault.app.domain.model.SpotifyArtistPage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** After this Spotify's page is given up for YouTube's, so the screen never waits without an end. */
private const val SPOTIFY_TIMEOUT_MS = 12_000L
private const val YOUTUBE_TIMEOUT_MS = 25_000L

@HiltViewModel
class ArtistViewModel @Inject constructor(
    private val musicRepository: MusicRepository,
    private val sessionManager: SessionManager
) : ViewModel() {

    val spotifyConnected: StateFlow<Boolean> = sessionManager.isSpotifyConnected

    private val _spotifyPage = MutableStateFlow<SpotifyArtistPage?>(null)
    val spotifyPage: StateFlow<SpotifyArtistPage?> = _spotifyPage.asStateFlow()

    private val _isFollowing = MutableStateFlow(false)
    val isFollowing: StateFlow<Boolean> = _isFollowing.asStateFlow()

    /** The listener's liked songs by the artist on screen. */
    val likedByArtist: StateFlow<List<Track>> = combine(musicRepository.getLikedTracks(), _spotifyPage) { liked, page ->
        if (page == null) emptyList()
        else liked.filter { track -> track.artist.split(", ").any { it.equals(page.name, ignoreCase = true) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Nothing could be loaded: the screen offers another try. */
    private val _failed = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private var loadJob: Job? = null
    private var loaded: Pair<String, Boolean>? = null

    private val _artistName = MutableStateFlow("")
    val artistName: StateFlow<String> = _artistName.asStateFlow()

    private val _artistPage = MutableStateFlow<ArtistPage?>(null)
    val artistPage: StateFlow<ArtistPage?> = _artistPage.asStateFlow()

    private val _subscriberCountText = MutableStateFlow<String?>(null)
    val subscriberCountText: StateFlow<String?> = _subscriberCountText.asStateFlow()

    private val _monthlyListenerCount = MutableStateFlow<String?>(null)
    val monthlyListenerCount: StateFlow<String?> = _monthlyListenerCount.asStateFlow()

    private val _description = MutableStateFlow<String?>(null)
    val description: StateFlow<String?> = _description.asStateFlow()

    private val _topSongs = MutableStateFlow<List<Track>>(emptyList())
    val topSongs: StateFlow<List<Track>> = _topSongs.asStateFlow()

    private val _latestAlbums = MutableStateFlow<List<Album>>(emptyList())
    val latestAlbums: StateFlow<List<Album>> = _latestAlbums.asStateFlow()

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isSubscribed = MutableStateFlow(false)
    val isSubscribed: StateFlow<Boolean> = _isSubscribed.asStateFlow()

    fun loadArtist(nameOrId: String, force: Boolean = false) {
        val request = nameOrId to spotifyConnected.value
        if (!force && request == loaded) return
        loaded = request
        loadJob?.cancel()
        _artistName.value = nameOrId
        _spotifyPage.value = null
        _artistPage.value = null
        _topSongs.value = emptyList()
        _latestAlbums.value = emptyList()
        _isFollowing.value = false
        _failed.value = false
        _isLoading.value = true

        loadJob = viewModelScope.launch(Dispatchers.IO) {
            val spotify = if (request.second) withTimeoutOrNull(SPOTIFY_TIMEOUT_MS) { loadSpotify(nameOrId) } else null
            if (spotify == null) withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) { loadYouTube(nameOrId) }
            _failed.value = spotify == null && _artistPage.value == null && _topSongs.value.isEmpty()
            _isLoading.value = false

            if (spotify != null) {
                launch { _isFollowing.value = musicRepository.isFollowingOnSpotify(spotify.id) }
                if (spotify.playlists.isEmpty()) _spotifyPage.value = spotify.copy(playlists = youTubePlaylists(spotify.name))
            }
        }
    }

    private suspend fun loadSpotify(nameOrId: String): SpotifyArtistPage? {
        // Spotify does not know YouTube's channel ids: that artist is looked up by name.
        val name = if (isChannelId(nameOrId)) YouTube.artist(nameOrId).getOrNull()?.artist?.title else nameOrId
        return name?.let { musicRepository.getSpotifyArtist(it) }?.also { _spotifyPage.value = it }
    }

    private fun isChannelId(nameOrId: String) = nameOrId.startsWith("UC") || nameOrId.startsWith("FEmusic_artist")

    private suspend fun youTubeArtist(nameOrId: String): ArtistPage? {
        val channelId = if (isChannelId(nameOrId)) nameOrId
        else YouTube.search(nameOrId, YouTube.SearchFilter.FILTER_ARTIST).getOrNull()?.items?.firstOrNull()?.id ?: nameOrId
        return YouTube.artist(channelId).getOrNull()
            ?: YouTube.searchSummary(nameOrId).getOrNull()?.summaries
                ?.firstOrNull { it.title.contains("Artist", ignoreCase = true) }?.items?.firstOrNull()?.id
                ?.let { YouTube.artist(it).getOrNull() }
    }

    /** For an artist without playlists on Spotify. */
    private suspend fun youTubePlaylists(name: String): List<ArtistPlaylist> =
        withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) { youTubeArtist(name) }
            ?.takeIf { it.artist.title.equals(name, ignoreCase = true) }
            ?.sections.orEmpty().flatMap { it.items }.filterIsInstance<PlaylistItem>().distinctBy { it.id }
            .map { ArtistPlaylist(it.id, it.title, it.author?.name.orEmpty(), it.thumbnail.orEmpty()) }

    private suspend fun loadYouTube(nameOrId: String) = coroutineScope {
        // The catalogue answers sooner; the artist page takes its place when it arrives.
        if (!spotifyConnected.value) {
            launch {
                val songs = musicRepository.getArtistTopSongs(nameOrId).getOrDefault(emptyList())
                if (_topSongs.value.isEmpty()) _topSongs.value = songs
            }
            launch { _latestAlbums.value = musicRepository.getArtistLatestAlbums(nameOrId).getOrDefault(emptyList()) }
        }

        val page = youTubeArtist(nameOrId) ?: return@coroutineScope
        _artistPage.value = page
        _subscriberCountText.value = page.subscriberCountText
        _monthlyListenerCount.value = page.monthlyListenerCount
        _description.value = page.description

        val topSongsSection = page.sections.find {
            it.title.equals("Top songs", ignoreCase = true) ||
            it.title.equals("Songs", ignoreCase = true) ||
            it.items.firstOrNull() is com.music.innertube.models.SongItem
        }
        val initialMapped = topSongsSection?.items?.filterIsInstance<com.music.innertube.models.SongItem>()?.map { song ->
            Track(
                id = song.id,
                title = song.title,
                artist = song.artists.joinToString(", ") { it.name }.ifEmpty { page.artist.title },
                album = song.album?.name ?: "",
                albumImageUrl = song.thumbnail,
                durationMs = (song.duration ?: 0) * 1000L,
                isExplicit = song.explicit
            )
        } ?: emptyList()

        if (initialMapped.isNotEmpty()) {
            _topSongs.value = initialMapped
        }

        loadFullTopSongs(page, topSongsSection, initialMapped)
    }

    /** Shown at once, taken back when Spotify refuses. */
    fun toggleFollow() {
        val artist = _spotifyPage.value ?: return
        val following = !_isFollowing.value
        _isFollowing.value = following
        viewModelScope.launch {
            if (musicRepository.setFollowingOnSpotify(artist.id, following).isFailure && _spotifyPage.value?.id == artist.id) {
                _isFollowing.value = !following
            }
        }
    }

    private suspend fun loadFullTopSongs(
        page: ArtistPage,
        topSongsSection: com.music.innertube.pages.ArtistSection?,
        initialSongs: List<Track>
    ) {
        val resultList = initialSongs.toMutableList()
        val seenIds = resultList.map { it.id }.toMutableSet()

        val moreEndpoint = topSongsSection?.moreEndpoint
        var fetchedTracks: List<Track> = emptyList()

        if (moreEndpoint != null) {
            val browseId = moreEndpoint.browseId
            if (browseId.startsWith("VL") || browseId.startsWith("PL")) {
                val playlistId = browseId.removePrefix("VL")
                val songs = YouTube.playlist(playlistId).getOrNull()?.songs
                    ?: YouTube.artistItems(moreEndpoint).getOrNull()?.items?.filterIsInstance<com.music.innertube.models.SongItem>()
                if (!songs.isNullOrEmpty()) {
                    fetchedTracks = songs.map { s ->
                        Track(
                            id = s.id,
                            title = s.title,
                            artist = s.artists.joinToString(", ") { it.name }.ifEmpty { page.artist.title },
                            album = s.album?.name ?: "",
                            albumImageUrl = s.thumbnail,
                            durationMs = (s.duration ?: 0) * 1000L,
                            isExplicit = s.explicit
                        )
                    }
                }
            } else {
                val songs = YouTube.artistItems(moreEndpoint).getOrNull()?.items?.filterIsInstance<com.music.innertube.models.SongItem>()
                    ?: YouTube.playlist(browseId).getOrNull()?.songs
                if (!songs.isNullOrEmpty()) {
                    fetchedTracks = songs.map { s ->
                        Track(
                            id = s.id,
                            title = s.title,
                            artist = s.artists.joinToString(", ") { it.name }.ifEmpty { page.artist.title },
                            album = s.album?.name ?: "",
                            albumImageUrl = s.thumbnail,
                            durationMs = (s.duration ?: 0) * 1000L,
                            isExplicit = s.explicit
                        )
                    }
                }
            }
        }

        if (fetchedTracks.isNotEmpty()) {
            val ordered = mutableListOf<Track>()
            val set = mutableSetOf<String>()
            for (track in fetchedTracks) {
                if (set.add(track.id)) {
                    ordered.add(track)
                }
            }
            for (track in initialSongs) {
                if (set.add(track.id)) {
                    ordered.add(track)
                }
            }
            resultList.clear()
            resultList.addAll(ordered)
            seenIds.clear()
            seenIds.addAll(set)
        }

        // If still fewer than 20 songs, supplement with artist song search (BitChord pattern)
        if (resultList.size < 20 && page.artist.title.isNotBlank()) {
            val searchResults = YouTube.search(page.artist.title, YouTube.SearchFilter.FILTER_SONG).getOrNull()
            searchResults?.items?.filterIsInstance<com.music.innertube.models.SongItem>()?.forEach { s ->
                if (resultList.size < 20 && seenIds.add(s.id)) {
                    resultList.add(
                        Track(
                            id = s.id,
                            title = s.title,
                            artist = s.artists.joinToString(", ") { it.name }.ifEmpty { page.artist.title },
                            album = s.album?.name ?: "",
                            albumImageUrl = s.thumbnail,
                            durationMs = (s.duration ?: 0) * 1000L,
                            isExplicit = s.explicit
                        )
                    )
                }
            }
        }

        if (resultList.isNotEmpty()) {
            _topSongs.value = resultList.take(20)
        }
    }

    fun toggleSubscribe() {
        _isSubscribed.value = !_isSubscribed.value
    }
}
