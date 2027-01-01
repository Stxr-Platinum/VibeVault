package com.vibevault.app.ui.viewmodel

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.YTItem
import com.music.innertube.models.Artist
import com.music.innertube.models.SongItem
import com.music.innertube.pages.SearchSummary
import com.music.innertube.pages.SearchSummaryPage
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.isSpotifyId
import com.vibevault.app.data.spotify.mergeSearchResultsForSpotify
import com.vibevault.app.data.spotify.sameSongAs
import com.vibevault.app.data.spotify.strictSpotifyOnly
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import com.vibevault.app.extensions.toTrack
import com.vibevault.app.ui.screens.search.SPOTIFY_SECTION
import com.vibevault.app.ui.screens.search.SearchCache
import com.vibevault.app.ui.screens.search.SearchHistoryManager
import com.vibevault.app.ui.screens.search.toHistoryItem
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLDecoder
import javax.inject.Inject

private const val SPOTIFY_TIMEOUT_MS = 4_000L
private const val YOUTUBE_TIMEOUT_MS = 12_000L

data class ItemsPage(
    val items: List<YTItem>,
    val continuation: String?,
)

@HiltViewModel
class OnlineSearchViewModel @Inject constructor(
    @ApplicationContext val context: Context,
    savedStateHandle: SavedStateHandle,
    private val sessionManager: SessionManager,
    private val musicRepository: MusicRepository,
    private val searchHistory: SearchHistoryManager,
) : ViewModel() {
    val query = try {
        URLDecoder.decode(savedStateHandle.get<String>("query")!!, "UTF-8")
    } catch (e: IllegalArgumentException) {
        savedStateHandle.get<String>("query")!!
    }

    val filter = MutableStateFlow<YouTube.SearchFilter?>(null)
    var summaryPage by mutableStateOf<com.music.innertube.pages.SearchSummaryPage?>(null)
    val viewStateMap = mutableStateMapOf<String, ItemsPage?>()

    private val spotifyConnected get() = sessionManager.isSpotifyConnected.value

    /** Results found with and without Spotify are different ones. */
    private val cacheKey get() = if (spotifyConnected) "spotify:$query" else query

    private suspend fun spotifySongs(): List<Track> =
        if (!spotifyConnected) emptyList()
        else withTimeoutOrNull(SPOTIFY_TIMEOUT_MS) { musicRepository.searchOnline(query).getOrNull() }.orEmpty().strictSpotifyOnly(true)

    /** Lists that could not be loaded, by filter. */
    val failed = mutableStateMapOf<String, Boolean>()
    var moreFailed by mutableStateOf(false)
        private set
    private val retries = MutableStateFlow(0)
    private var moreJob: Job? = null

    fun retry() {
        retries.value++
    }

    fun rememberPlayed(song: SongItem) = searchHistory.add(song.toHistoryItem())

    init {
        viewModelScope.launch {
            // Another chip or another try drops the search still running.
            combine(filter, retries) { currentFilter, _ -> currentFilter }.collectLatest { currentFilter ->
                val key = currentFilter?.value ?: "all"
                moreJob?.cancel()
                moreFailed = false
                failed.remove(key)
                val loaded = if (currentFilter == null) loadSummary() else loadTab(currentFilter, key)
                if (!loaded) failed[key] = true
            }
        }
    }

    /** Spotify and YouTube are asked at the same time; a slow or broken one never holds back the other for long. */
    private suspend fun loadSummary(): Boolean = coroutineScope {
        SearchCache.getOnlineSummary(cacheKey)?.let {
            summaryPage = it
            return@coroutineScope true
        }
        val youTube = async { withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) { YouTube.searchSummary(query).getOrNull() } }
        val spotify = spotifySongs()
        if (summaryPage == null && spotify.isNotEmpty()) summaryPage = withSpotifyFirst(SearchSummaryPage(emptyList()), spotify, spotifyConnected)
        val found = youTube.await() ?: return@coroutineScope summaryPage != null
        val page = withSpotifyFirst(found, spotify, spotifyConnected)
        summaryPage = page
        // Without Spotify's answer the page is not complete: it is asked again next time.
        if (!spotifyConnected || spotify.isNotEmpty()) SearchCache.saveOnlineSummary(cacheKey, page)
        true
    }

    private suspend fun loadTab(currentFilter: YouTube.SearchFilter, key: String): Boolean = coroutineScope {
        SearchCache.getOnlineTab(cacheKey, key)?.let {
            if (viewStateMap[key] == null) viewStateMap[key] = it
            return@coroutineScope true
        }
        val songsTab = currentFilter == YouTube.SearchFilter.FILTER_SONG
        val youTube = async { withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) { YouTube.search(query, currentFilter).getOrNull() } }
        val spotify = if (songsTab) spotifySongs() else emptyList()
        if (viewStateMap[key] == null && spotify.isNotEmpty()) viewStateMap[key] = ItemsPage(mergeSongs(emptyList(), spotify, spotifyConnected), null)
        val found = youTube.await() ?: return@coroutineScope viewStateMap[key] != null
        val page = ItemsPage(
            items = (if (songsTab) mergeSongs(found.items, spotify, spotifyConnected) else found.items).distinctBy { it.id },
            continuation = found.continuation
        )
        viewStateMap[key] = page
        if (!songsTab || !spotifyConnected || spotify.isNotEmpty()) SearchCache.saveOnlineTab(cacheKey, key, page)
        true
    }

    fun loadMore() {
        val currentFilter = filter.value
        val filterKey = currentFilter?.value ?: "all"
        val currentPage = viewStateMap[filterKey] ?: return
        val continuation = currentPage.continuation ?: return
        
        if (moreJob?.isActive == true) return
        moreFailed = false
        moreJob = viewModelScope.launch {
            val result = withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) { YouTube.searchContinuation(continuation).getOrNull() }
            if (result == null) {
                moreFailed = true
                return@launch
            }
            viewStateMap[filterKey] = ItemsPage(
                items = (currentPage.items + result.items.filterNot { it is SongItem && isOnSpotify(it, currentPage.items) }).distinctBy { it.id },
                continuation = result.continuation
            )
        }
    }
}

internal fun Track.toSongItem() = SongItem(
    id = id,
    title = title,
    artists = listOf(Artist(name = artist, id = null)),
    duration = (durationMs / 1000).toInt(),
    thumbnail = albumImageUrl,
    explicit = isExplicit,
)

/** Spotify's songs, then the ones only YouTube has; everything that is no song keeps its place after them. */
internal fun mergeSongs(items: List<YTItem>, spotify: List<Track>, connected: Boolean): List<YTItem> {
    if (!connected) return items
    val songs = items.filterIsInstance<SongItem>().associateBy { it.id }
    val merged = mergeSearchResultsForSpotify(spotify, songs.values.map { it.toTrack() }, connected = true)
    return merged.map { songs[it.id] ?: it.toSongItem() } + items.filter { it !is SongItem }
}

private fun isOnSpotify(song: SongItem, shown: List<YTItem>): Boolean {
    val track = song.toTrack()
    return shown.any { it is SongItem && isSpotifyId(it.id) && it.toTrack().sameSongAs(track) }
}

internal fun withSpotifyFirst(page: SearchSummaryPage, spotify: List<Track>, connected: Boolean): SearchSummaryPage {
    if (!connected || spotify.isEmpty()) return page
    val first = SearchSummary(SPOTIFY_SECTION, spotify.map { it.toSongItem() })
    val others = page.summaries.mapNotNull { summary ->
        // Songs Spotify has too are already in the first section.
        val items = summary.items.filterNot { it is SongItem && isOnSpotify(it, first.items) }
        if (items.isEmpty()) null else summary.copy(items = items)
    }
    return SearchSummaryPage(listOf(first) + others)
}
