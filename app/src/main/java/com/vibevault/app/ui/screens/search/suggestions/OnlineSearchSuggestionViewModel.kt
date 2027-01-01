/**
 * vivimusic Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.ui.screens.search.suggestions

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.innertube.YouTube
import com.music.innertube.models.WatchEndpoint
import com.music.innertube.models.YTItem
import com.music.innertube.models.filterExplicit
import com.music.innertube.models.filterVideoSongs
import com.music.innertube.utils.YouTubeUrlParser
import com.vibevault.app.constants.HideExplicitKey
import com.vibevault.app.constants.HideVideoSongsKey

import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.strictSpotifyOnly
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import com.vibevault.app.ui.screens.search.SearchCache
import com.vibevault.app.ui.viewmodel.mergeSongs
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.get
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

private const val TIMEOUT_MS = 6_000L
private const val SPOTIFY_TIMEOUT_MS = 1_500L

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
@HiltViewModel
class OnlineSearchSuggestionViewModel
@Inject
constructor(
    @ApplicationContext val context: Context,
    private val sessionManager: SessionManager,
    private val musicRepository: MusicRepository,
) : ViewModel() {
    val query = MutableStateFlow("")
    private val _viewState = MutableStateFlow(SearchSuggestionViewState())
    val viewState = _viewState.asStateFlow()

    init {
        viewModelScope.launch {
            query
                .map { it.trim() }
                .distinctUntilChanged()
                // A cleared bar empties the list at once.
                .debounce { if (it.isEmpty()) 0L else 120L }
                .flatMapLatest { query ->
                    if (query.isEmpty()) {
                        flowOf(SearchSuggestionViewState())
                    } else {
                        flow {
                            val cachedSuggestions = SearchCache.getCachedAutocompleteSuggestions(context, query)
                            val cachedState = SearchCache.getSuggestionState(query)
                            if (cachedState != null) {
                                emit(cachedState)
                            } else if (!cachedSuggestions.isNullOrEmpty()) {
                                emit(SearchSuggestionViewState(suggestions = cachedSuggestions))
                            }

                            val parsedUrl = YouTubeUrlParser.parse(query)
                            val parsedItem = if (parsedUrl != null) fetchParsedUrlItem(parsedUrl) else null
                            
                            val (result, spotify) = coroutineScope {
                                val songs = async { if (parsedUrl == null) spotifySongs(query) else emptyList() }
                                val found = if (parsedUrl != null) null
                                else withTimeoutOrNull(TIMEOUT_MS) { YouTube.searchSuggestions(query).getOrNull() }
                                found to songs.await()
                            }
                            // No answer: what is on screen stays, and the next letter asks again.
                            if (result == null && spotify.isEmpty() && parsedItem == null) return@flow
                            val hideExplicit = context.dataStore.get(HideExplicitKey, false)
                            val hideVideoSongs = context.dataStore.get(HideVideoSongsKey, false)

                            val suggestions = result?.queries.orEmpty()
                            if (suggestions.isNotEmpty()) {
                                SearchCache.saveAutocompleteSuggestions(context, query, suggestions)
                            }

                            val newState = SearchSuggestionViewState(
                                suggestions = suggestions,
                                items = listOfNotNull(parsedItem) +
                                        mergeSongs(result?.recommendedItems.orEmpty(), spotify, spotify.isNotEmpty())
                                            .distinctBy { it.id }
                                            .filter { it.id != parsedItem?.id }
                                            .filterExplicit(hideExplicit)
                                            .filterVideoSongs(hideVideoSongs),
                                isFromLink = parsedUrl != null
                            )
                            if (result != null) SearchCache.saveSuggestionState(query, newState)
                            emit(newState)
                        }
                    }
                }.collect {
                    _viewState.value = it
                }
        }
    }

    /** The first few songs Spotify has, while it is connected. */
    private suspend fun spotifySongs(query: String): List<Track> =
        if (!sessionManager.isSpotifyConnected.value) emptyList()
        else withTimeoutOrNull(SPOTIFY_TIMEOUT_MS) { musicRepository.searchOnline(query).getOrNull() }
            .orEmpty().strictSpotifyOnly(true).take(4)

    private suspend fun fetchParsedUrlItem(parsedUrl: YouTubeUrlParser.ParsedUrl): YTItem? {
        println("[LINK_PARSE_DEBUG] Fetching metadata for: $parsedUrl")
        return try {
            val item = when (parsedUrl) {
                is YouTubeUrlParser.ParsedUrl.Video -> {
                    YouTube.queue(listOf(parsedUrl.id)).getOrNull()?.firstOrNull()
                }

                is YouTubeUrlParser.ParsedUrl.Artist -> {
                    YouTube.artist(parsedUrl.id).getOrNull()?.artist
                }
            }
            println("[LINK_PARSE_DEBUG] Fetch successful: ${item?.id} (${item?.javaClass?.simpleName})")
            item
        } catch (e: Exception) {
            println("[LINK_PARSE_DEBUG] Fetch failed: ${e.message}")
            e.printStackTrace()
            null
        }
    }
}

data class SearchSuggestionViewState(
    val suggestions: List<String> = emptyList(),
    val items: List<YTItem> = emptyList(),
    val isFromLink: Boolean = false,
)
