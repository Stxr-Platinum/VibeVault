package com.vibevault.app.ui.screens.search.suggestions

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.SongItem
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.isSpotifyId
import com.vibevault.app.data.stats.ListeningStats
import com.vibevault.app.data.stats.ReplayPeriod
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import com.vibevault.app.ui.screens.search.SearchCache
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class SuggestionsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val sessionManager: SessionManager
) : ViewModel() {

    private val TAG = "SuggestionsViewModel"
    private var currentLoadedRegion: String? = null

    private val _suggestionTracks = MutableStateFlow<List<SuggestionTrack>?>(null)
    val suggestionTracks: StateFlow<List<SuggestionTrack>?> = _suggestionTracks.asStateFlow()

    private val _suggestionArtists = MutableStateFlow<List<SuggestionArtist>?>(null)
    val suggestionArtists: StateFlow<List<SuggestionArtist>?> = _suggestionArtists.asStateFlow()

    private val _suggestionAlbums = MutableStateFlow<List<SuggestionAlbum>?>(null)
    val suggestionAlbums: StateFlow<List<SuggestionAlbum>?> = _suggestionAlbums.asStateFlow()

    private val _suggestionVideos = MutableStateFlow<List<SuggestionTrack>?>(null)
    val suggestionVideos: StateFlow<List<SuggestionTrack>?> = _suggestionVideos.asStateFlow()

    private val _youtubeNewReleases = MutableStateFlow<List<AlbumItem>?>(null)
    val youtubeNewReleases: StateFlow<List<AlbumItem>?> = _youtubeNewReleases.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isManualLoading = MutableStateFlow(false)
    val isManualLoading: StateFlow<Boolean> = _isManualLoading.asStateFlow()

    val jumpBackInTracks: StateFlow<List<Track>> = musicRepository.getRecentlyPlayed(12)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Observe SearchCache flow so any background preloading or updates reflect immediately
        viewModelScope.launch {
            SearchCache.cachedSuggestionsFlow.collect { cached ->
                cached?.let { applyCachedPayload(it) }
            }
        }

        // Load cache initially so there's zero-delay display
        SearchCache.getCachedSuggestions(context)?.let { cached ->
            applyCachedPayload(cached)
        }

        // Silently update in background without wiping UI
        refresh(force = false)
    }

    private fun applyCachedPayload(cached: com.vibevault.app.ui.screens.search.CachedSuggestionsPayload) {
        // The charts are only for somebody without a listening history.
        val tracks = cached.personalizedTracks.ifEmpty { cached.tracks }
        if (tracks.isNotEmpty() && _suggestionTracks.value != tracks) {
            _suggestionTracks.value = tracks
        }
        if (cached.tracks.isNotEmpty()) {
            val artists = cached.artists.ifEmpty { AppleMusicScraper.getTrendingArtists(cached.tracks) }
            if (_suggestionArtists.value != artists) {
                _suggestionArtists.value = artists
            }
        }
        if (cached.albums.isNotEmpty() && _suggestionAlbums.value != cached.albums) {
            _suggestionAlbums.value = cached.albums
        }
        if (cached.videos.isNotEmpty() && _suggestionVideos.value != cached.videos) {
            _suggestionVideos.value = cached.videos
        }
        if (cached.newReleases.isNotEmpty()) {
            val mapped = cached.newReleases.map { it.toAlbumItem() }
            if (_youtubeNewReleases.value != mapped) {
                _youtubeNewReleases.value = mapped
            }
        }
        if (cached.region.isNotBlank()) {
            currentLoadedRegion = cached.region
        }
    }

    /**
     * Called whenever the search screen is opened: shows cached data immediately
     * and performs a seamless background refresh if needed.
     */
    fun onScreenOpened() {
        if (_suggestionTracks.value.isNullOrEmpty()) {
            SearchCache.getCachedSuggestions(context)?.let { applyCachedPayload(it) }
        }
        refresh(force = false, isManual = false)
    }

    fun clearAndRefresh(countryCode: String = "system", force: Boolean = false, isManual: Boolean = true) {
        refresh(countryCode = countryCode, force = force, isManual = isManual)
    }

    fun refresh(countryCode: String = "system", force: Boolean = false, isManual: Boolean = false) {
        val resolvedCode = if (countryCode == "system") {
            java.util.Locale.getDefault().country.lowercase().ifBlank { "us" }
        } else {
            countryCode.lowercase()
        }

        if (!force && currentLoadedRegion == resolvedCode && _suggestionTracks.value != null && !isManual) {
            viewModelScope.launch(Dispatchers.IO) { refreshPersonal(force = false) }
            return
        }
        if (!_isLoading.compareAndSet(false, true)) return

        viewModelScope.launch(Dispatchers.IO) {
            _isManualLoading.value = isManual

            try {
                coroutineScope {
                    launch { refreshPersonal(force) }

                    launch {
                        val charts = runCatching { AppleMusicScraper.fetchTopSongs(resolvedCode) }.getOrDefault(emptyList())
                        if (charts.isNotEmpty()) {
                            SearchCache.saveSuggestions(
                                context,
                                region = resolvedCode,
                                tracks = charts,
                                artists = AppleMusicScraper.getTrendingArtists(charts)
                            )
                        }
                    }

                    launch {
                        try {
                            val albums = AppleMusicScraper.fetchTopAlbums(resolvedCode)
                            if (albums.isNotEmpty()) {
                                _suggestionAlbums.value = albums
                                SearchCache.saveSuggestions(context, region = resolvedCode, albums = albums)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to fetch albums", e)
                        }
                    }

                    launch {
                        try {
                            var videos = AppleMusicScraper.fetchTopVideos(resolvedCode)
                            if (videos.isEmpty()) {
                                // Secondary fallback: YouTube Music Videos so videos are NEVER empty
                                val ytVideos = YouTube.search("trending music videos", YouTube.SearchFilter.FILTER_VIDEO).getOrNull()
                                val songItems = ytVideos?.items?.filterIsInstance<SongItem>().orEmpty()
                                if (songItems.isNotEmpty()) {
                                    videos = songItems.take(20).mapIndexed { idx, s ->
                                        SuggestionTrack(
                                            rank = idx + 1,
                                            title = s.title,
                                            artist = s.artists.joinToString(", ") { it.name }.ifBlank { "YouTube Music" },
                                            thumbnailUrl = s.thumbnail.replace(Regex("(\\d+)x(\\d+)"), "1920x1080"),
                                            appleMusicUrl = "https://www.youtube.com/watch?v=${s.id}"
                                        )
                                    }
                                }
                            }
                            if (videos.isNotEmpty()) {
                                _suggestionVideos.value = videos
                                SearchCache.saveSuggestions(context, region = resolvedCode, videos = videos)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to fetch videos", e)
                        }
                    }

                    launch {
                        try {
                            YouTube.newReleaseAlbums().onSuccess { albums ->
                                // Dynamically prioritize by user's listening history artists
                                val recentTracks = musicRepository.getRecentlyPlayed(50).firstOrNull().orEmpty()
                                val listenedArtists = recentTracks.map { it.artist.lowercase().trim() }
                                    .filter { it.isNotBlank() && it != "unknown" }
                                    .toSet()

                                val sortedAlbums = albums.sortedByDescending { album ->
                                    val albumArtist = album.artists?.firstOrNull()?.name?.lowercase()?.trim() ?: ""
                                    if (listenedArtists.any { it.contains(albumArtist) || albumArtist.contains(it) }) 1 else 0
                                }
                                _youtubeNewReleases.value = sortedAlbums
                                SearchCache.saveSuggestions(context, region = resolvedCode, newReleases = sortedAlbums)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to fetch YouTube new releases", e)
                        }
                    }
                }

                currentLoadedRegion = resolvedCode
            } catch (e: Exception) {
                Log.e(TAG, "Error loading suggestions", e)
                currentLoadedRegion = null
            } finally {
                _isLoading.value = false
                _isManualLoading.value = false
            }
        }
    }

    private val personalLock = Mutex()
    private var personalBasis = emptyList<String>()
    private var personalSource: Boolean? = null
    private var personalAt = 0L

    /** Songs similar to what is listened to most and what was played last. */
    private suspend fun refreshPersonal(force: Boolean) {
        if (!personalLock.tryLock()) return
        try {
            val latest = musicRepository.getRecentlyPlayed(50).firstOrNull().orEmpty() +
                musicRepository.getSpotifyRecentlyPlayed().firstOrNull().orEmpty()
            val summary = ListeningStats.summary(ReplayPeriod.ALL_TIME)
            val mostPlayed = summary.songs.map { it.song }
            val seeds = suggestionSeeds(mostPlayed, latest)
            val shown = SearchCache.getCachedSuggestions(context)?.personalizedTracks.orEmpty()
            if (seeds.isEmpty()) {
                if (shown.isNotEmpty()) SearchCache.saveSuggestions(context, personalizedTracks = emptyList())
                return
            }
            val basis = seeds.map { it.id }
            val connected = sessionManager.isSpotifyConnected.value
            val now = System.currentTimeMillis()
            // The list must not change under the user after every single song.
            val upToDate = personalSource == connected && (basis == personalBasis || now - personalAt < 30 * 60_000)
            if (!force && shown.isNotEmpty() && upToDate) return

            val heard = latest + mostPlayed
            var similar = coroutineScope {
                seeds.map { seed -> async { musicRepository.getSimilarTracks(seed).getOrNull().orEmpty() } }.awaitAll()
            }
            var picked = pickSuggestions(similar, heard)
            if (picked.size < SUGGESTION_COUNT) {
                val artists = seeds.map { ListeningStats.primaryArtist(it.artist) ?: it.artist }.take(3)
                similar = similar + coroutineScope {
                    artists.map { async { musicRepository.getArtistTopSongs(it).getOrNull().orEmpty() } }.awaitAll()
                }
                picked = pickSuggestions(similar, heard)
            }
            if (picked.isEmpty()) return
            SearchCache.saveSuggestions(
                context,
                personalizedTracks = picked.mapIndexed { index, track ->
                    SuggestionTrack(
                        rank = index + 1,
                        title = track.title,
                        artist = track.artist,
                        thumbnailUrl = track.albumImageUrl.ifBlank { null },
                        id = track.id,
                        album = track.album,
                        durationMs = track.durationMs
                    )
                }
            )
            personalBasis = basis
            personalSource = connected
            personalAt = now
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to find songs similar to the listening history", e)
        } finally {
            personalLock.unlock()
        }
    }

    private fun artistMatches(ytArtistName: String, appleMusicArtist: String): Boolean {
        val ytNorm = ytArtistName.trim().lowercase()
        val apNorm = appleMusicArtist.trim().lowercase()
        return apNorm.contains(ytNorm) || ytNorm.contains(apNorm)
    }

    fun playTrack(track: SuggestionTrack, onPlay: (Track) -> Unit) {
        if (track.id != null) {
            onPlay(
                Track(
                    id = track.id,
                    title = track.title,
                    artist = track.artist,
                    album = track.album.orEmpty(),
                    albumImageUrl = track.thumbnailUrl.orEmpty(),
                    durationMs = track.durationMs,
                    source = if (isSpotifyId(track.id)) "spotify" else "youtube"
                )
            )
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val query = "${track.title} ${track.artist}"
            YouTube.search(query, YouTube.SearchFilter.FILTER_SONG).onSuccess { searchResult ->
                val songs = searchResult.items.filterIsInstance<SongItem>()
                val bestMatch = songs.firstOrNull { s ->
                    s.title.equals(track.title, ignoreCase = true) &&
                            s.artists.any { a -> artistMatches(a.name, track.artist) }
                } ?: songs.firstOrNull { s ->
                    s.title.contains(track.title, ignoreCase = true) &&
                            s.artists.any { a -> artistMatches(a.name, track.artist) }
                } ?: songs.firstOrNull { s ->
                    s.artists.any { a -> artistMatches(a.name, track.artist) }
                } ?: songs.firstOrNull()

                if (bestMatch != null) {
                    val resolvedTrack = Track(
                        id = bestMatch.id,
                        title = bestMatch.title,
                        artist = bestMatch.artists.joinToString(", ") { it.name }.ifBlank { track.artist },
                        album = bestMatch.album?.name ?: "",
                        albumImageUrl = bestMatch.thumbnail.ifBlank { track.thumbnailUrl ?: "" },
                        durationMs = (bestMatch.duration ?: 0) * 1000L,
                        isVideo = bestMatch.isVideoSong
                    )
                    withContext(Dispatchers.Main) {
                        onPlay(resolvedTrack)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "\"${track.title}\" not found on YouTube Music", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Search failed for \"${track.title}\"", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun playVideo(video: SuggestionTrack, onPlay: (Track) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val query = "${video.title} ${video.artist}"
            YouTube.search(query, YouTube.SearchFilter.FILTER_VIDEO).onSuccess { searchResult ->
                val songs = searchResult.items.filterIsInstance<SongItem>()
                val bestMatch = songs.firstOrNull { s ->
                    s.title.equals(video.title, ignoreCase = true) &&
                            s.artists.any { a -> artistMatches(a.name, video.artist) }
                } ?: songs.firstOrNull { s ->
                    s.title.contains(video.title, ignoreCase = true) &&
                            s.artists.any { a -> artistMatches(a.name, video.artist) }
                } ?: songs.firstOrNull { s ->
                    s.artists.any { a -> artistMatches(a.name, video.artist) }
                } ?: songs.firstOrNull()

                if (bestMatch != null) {
                    val resolvedTrack = Track(
                        id = bestMatch.id,
                        title = bestMatch.title,
                        artist = bestMatch.artists.joinToString(", ") { it.name }.ifBlank { video.artist },
                        album = bestMatch.album?.name ?: "",
                        albumImageUrl = bestMatch.thumbnail.ifBlank { video.thumbnailUrl ?: "" },
                        durationMs = (bestMatch.duration ?: 0) * 1000L,
                        isVideo = true
                    )
                    withContext(Dispatchers.Main) {
                        onPlay(resolvedTrack)
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Video \"${video.title}\" not found", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Search failed for video", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun navigateToArtist(artist: SuggestionArtist, onNavigate: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            YouTube.search(artist.name, YouTube.SearchFilter.FILTER_ARTIST).onSuccess { searchResult ->
                val firstArtist = searchResult.items.filterIsInstance<ArtistItem>().firstOrNull()
                withContext(Dispatchers.Main) {
                    onNavigate(firstArtist?.id ?: artist.name)
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    onNavigate(artist.name)
                }
            }
        }
    }

    fun navigateToAlbum(album: SuggestionAlbum, onNavigate: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val query = "${album.title} ${album.artist}"
            YouTube.search(query, YouTube.SearchFilter.FILTER_ALBUM).onSuccess { searchResult ->
                val firstAlbum = searchResult.items.filterIsInstance<AlbumItem>().firstOrNull()
                withContext(Dispatchers.Main) {
                    if (firstAlbum != null) {
                        onNavigate(firstAlbum.id)
                    } else {
                        Toast.makeText(context, "Album \"${album.title}\" not found", Toast.LENGTH_SHORT).show()
                    }
                }
            }.onFailure {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Search failed for album", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
