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
import com.vibevault.app.ui.screens.search.SearchCache
import com.vibevault.app.ui.screens.search.SearchHistoryManager
import com.vibevault.app.ui.screens.search.toHistoryItem
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.net.URLDecoder
import javax.inject.Inject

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
        if (spotifyConnected) musicRepository.searchOnline(query).getOrNull().orEmpty().strictSpotifyOnly(true) else emptyList()

    fun rememberOpened(item: YTItem) = searchHistory.add(item.toHistoryItem())

    init {
        viewModelScope.launch {
            filter.collect { currentFilter ->
                val filterKey = currentFilter?.value ?: "all"
                if (currentFilter == null) {
                    val cachedSummary = SearchCache.getOnlineSummary(cacheKey)
                    if (cachedSummary != null && summaryPage == null) {
                        summaryPage = cachedSummary
                    }
                    val spotify = spotifySongs()
                    YouTube.searchSummary(query).recoverCatching { error ->
                        if (spotify.isEmpty()) throw error else SearchSummaryPage(emptyList())
                    }.onSuccess { found ->
                        val searchSummaryPage = withSpotifyFirst(found, spotify, spotifyConnected)
                        if (summaryPage != searchSummaryPage) {
                            summaryPage = searchSummaryPage
                        }
                        SearchCache.saveOnlineSummary(cacheKey, searchSummaryPage)
                        searchSummaryPage.summaries.firstOrNull()?.items?.firstOrNull()?.thumbnail?.let {
                            searchHistory.setQueryArtwork(query, it)
                        }
                    }.onFailure {
                        it.printStackTrace()
                    }
                } else {
                    val cachedTab = SearchCache.getOnlineTab(cacheKey, filterKey)
                    if (cachedTab != null && viewStateMap[filterKey] == null) {
                        viewStateMap[filterKey] = cachedTab
                    }
                    val songsTab = currentFilter == YouTube.SearchFilter.FILTER_SONG
                    val spotify = if (songsTab) spotifySongs() else emptyList()
                    YouTube.search(query, currentFilter).onSuccess { searchResult ->
                        val freshPage = ItemsPage(
                            items = (if (songsTab) mergeSongs(searchResult.items, spotify, spotifyConnected) else searchResult.items).distinctBy { it.id },
                            continuation = searchResult.continuation
                        )
                        if (viewStateMap[filterKey] != freshPage) {
                            viewStateMap[filterKey] = freshPage
                        }
                        SearchCache.saveOnlineTab(cacheKey, filterKey, freshPage)
                    }.onFailure {
                        it.printStackTrace()
                    }
                }
            }
        }
    }

    fun loadMore() {
        val currentFilter = filter.value
        val filterKey = currentFilter?.value ?: "all"
        val currentPage = viewStateMap[filterKey] ?: return
        val continuation = currentPage.continuation ?: return
        
        viewModelScope.launch {
            YouTube.searchContinuation(continuation)
                .onSuccess { result ->
                    viewStateMap[filterKey] = ItemsPage(
                        items = (currentPage.items + result.items.filterNot { it is SongItem && isOnSpotify(it, currentPage.items) }).distinctBy { it.id },
                        continuation = result.continuation
                    )
                }.onFailure {
                    it.printStackTrace()
                }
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
    val known = spotify.map { it.id }.toSet()
    val others = page.summaries.mapNotNull { summary ->
        // Songs Spotify has too are already in the first section.
        val items = mergeSongs(summary.items, spotify, connected = true).filter { it.id !in known }
        if (items.isEmpty()) null else summary.copy(items = items)
    }
    return SearchSummaryPage(listOf(SearchSummary("Spotify", spotify.map { it.toSongItem() })) + others)
}
