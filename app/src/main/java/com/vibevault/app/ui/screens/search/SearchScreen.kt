package com.vibevault.app.ui.screens.search

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.screens.search.suggestions.OnlineSearchSuggestionViewModel
import com.vibevault.app.ui.screens.search.suggestions.SuggestionsTabContent
import com.vibevault.app.ui.screens.search.suggestions.SuggestionsViewModel

private const val MAX_SUGGESTIONS = 4
private const val MAX_RELATED = 6

/** What the Search tab or the results page asks of the screen; the screen takes it back once done. */
enum class SearchRequest { SHOW_ROOT, TYPE, TYPE_NEW }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    request: MutableState<SearchRequest?>,
    onTrackClick: (String, List<Track>) -> Unit,
    onNavigateToOnlineSearch: (String) -> Unit,
    onPlaylistClick: (String) -> Unit = {},
    onArtistClick: (String) -> Unit = {},
    onSwipeToQueue: ((Track) -> Unit)? = null,
    playback: RowPlayback = RowPlayback(),
    viewModel: SearchViewModel = hiltViewModel(),
    suggestionViewModel: OnlineSearchSuggestionViewModel = hiltViewModel(),
    suggestionsViewModel: SuggestionsViewModel = hiltViewModel()
) {
    val searchHistoryManager = viewModel.searchHistory
    var query by rememberSaveable { mutableStateOf("") }
    var searchActive by rememberSaveable { mutableStateOf(false) }

    val suggestionViewState by suggestionViewModel.viewState.collectAsStateWithLifecycle()
    val searchHistory by searchHistoryManager.history.collectAsStateWithLifecycle()
    val jumpBackInTracks by suggestionsViewModel.jumpBackInTracks.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        suggestionsViewModel.onScreenOpened()
    }

    val inputFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val startTyping = {
        searchActive = true
        inputFocus.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(request.value) {
        when (request.value) {
            SearchRequest.SHOW_ROOT -> searchActive = false
            SearchRequest.TYPE -> startTyping()
            SearchRequest.TYPE_NEW -> {
                query = ""
                suggestionViewModel.query.value = ""
                startTyping()
            }
            null -> return@LaunchedEffect
        }
        request.value = null
    }

    val searchBarHorizontalPadding by animateDpAsState(
        targetValue = if (searchActive) 0.dp else 16.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "SearchBarHorizontalPadding"
    )
    val searchBarVerticalPadding by animateDpAsState(
        targetValue = if (searchActive) 0.dp else 8.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "SearchBarVerticalPadding"
    )

    fun performSearch(targetQuery: String) {
        val trimmed = targetQuery.trim()
        if (trimmed.isNotBlank()) {
            // The results page can send you back to the bar with these words still in it.
            query = trimmed
            suggestionViewModel.query.value = trimmed
            searchActive = false
            onNavigateToOnlineSearch(trimmed)
        }
    }

    fun openRecent(item: SearchHistoryItem) {
        searchHistoryManager.add(item)
        searchActive = false
        onTrackClick(item.id, listOf(item.toTrack()))
    }

    Scaffold(
        topBar = {
            SearchBar(
                inputField = {
                    SearchBarDefaults.InputField(
                        query = query,
                        onQueryChange = {
                            query = it
                            suggestionViewModel.query.value = it
                        },
                        onSearch = {
                            performSearch(query)
                        },
                        expanded = searchActive,
                        onExpandedChange = { searchActive = it },
                        modifier = Modifier.focusRequester(inputFocus),
                        placeholder = {
                            DynamicSearchPlaceholder(
                                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        },
                        leadingIcon = {
                            IconButton(onClick = {
                                if (searchActive) {
                                    searchActive = false
                                    query = ""
                                    suggestionViewModel.query.value = ""
                                } else {
                                    startTyping()
                                }
                            }) {
                                Icon(
                                    imageVector = if (searchActive) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.Search,
                                    contentDescription = if (searchActive) "Back" else "Search",
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = {
                                    query = ""
                                    suggestionViewModel.query.value = ""
                                }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear",
                                        tint = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    )
                },
                expanded = searchActive,
                onExpandedChange = { searchActive = it },
                colors = SearchBarDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = searchBarHorizontalPadding)
                    .padding(vertical = searchBarVerticalPadding)
            ) {
                // ── Search Active Dropdown Overlay ──────────────────────────────
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                    contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 16.dp)
                ) {
                    // 1. "Jump Back In" Section (Listening History)
                    if (query.isEmpty() && jumpBackInTracks.isNotEmpty()) {
                        item(key = "jump_back_in_header") {
                            Text(
                                text = "Jump Back In",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp)
                            )
                        }
                        item(key = "jump_back_in_row") {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(jumpBackInTracks, key = { "jbi_${it.id}" }) { track ->
                                    val isDark = isSystemInDarkTheme()
                                    val shape = RoundedCornerShape(12.dp)
                                    val cardFill = if (isDark) Color.Black.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.10f)
                                    val cardBorder = if (isDark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.06f)

                                    Box(
                                        modifier = Modifier
                                            .width(104.dp)
                                            .clip(shape)
                                            .background(cardFill)
                                            .border(0.75.dp, cardBorder, shape)
                                            .clickable {
                                                searchActive = false
                                                onTrackClick(track.id, listOf(track))
                                            }
                                            .padding(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .matchParentSize()
                                                .blur(8.dp)
                                                .background(cardFill.copy(alpha = 0.05f))
                                        )
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            AsyncImage(
                                                model = track.albumImageUrl,
                                                contentDescription = track.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(92.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = track.title,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = track.artist,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2. Recents
                    if (query.isEmpty() && searchHistory.isNotEmpty()) {
                        item(key = "recents_header") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 20.dp, end = 12.dp, top = 12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Recents",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                TextButton(onClick = { searchHistoryManager.clearHistory() }) {
                                    Text("Clear", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        items(searchHistory, key = { it.id }) { recent ->
                            RecentRow(
                                item = recent,
                                onClick = { openRecent(recent) },
                                onRemove = { searchHistoryManager.remove(recent) }
                            )
                        }
                    }

                    // 3. While typing: what to search for, then songs and more that match already
                    val typed = query.trim()
                    if (typed.isNotEmpty()) {
                        val terms = (listOf(typed) + suggestionViewState.suggestions.map { it.replace("+", " ") })
                            .distinctBy { it.lowercase() }.take(MAX_SUGGESTIONS)
                        items(terms, key = { "term_$it" }) { term ->
                            SuggestionRow(
                                term = term,
                                isQueryAction = term == typed,
                                onFill = if (term == typed) null else ({
                                    query = term
                                    suggestionViewModel.query.value = term
                                }),
                                onClick = { performSearch(term) },
                            )
                        }
                        val related = suggestionViewState.items.take(MAX_RELATED)
                        if (related.isNotEmpty()) {
                            item(key = "related_divider") {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                                )
                            }
                            items(related, key = { "related_${it.id}" }) { item ->
                                SearchRow(
                                    item = item,
                                    playback = playback,
                                    typing = true,
                                    onTrackClick = { id, tracks ->
                                        searchActive = false
                                        onTrackClick(id, tracks)
                                    },
                                    onPlaylistClick = { searchActive = false; onPlaylistClick(it) },
                                    onArtistClick = { searchActive = false; onArtistClick(it) },
                                    onSwipeToQueue = onSwipeToQueue,
                                    onPlay = { searchHistoryManager.add(it.toHistoryItem()) },
                                )
                            }
                        }
                    }
                }
            }
        },
        // Only sees taps no row or button has taken.
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { startTyping() }) }
    ) { innerPadding ->
        // ── Main Inactive Content: Replicated Vivi-Music Suggestions Tab ──────
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            SuggestionsTabContent(
                viewModel = suggestionsViewModel,
                onTrackPlay = { track ->
                    onTrackClick(track.id, listOf(track))
                },
                onAlbumClick = { albumId ->
                    onPlaylistClick("album:$albumId")
                },
                onArtistClick = { artistName ->
                    onArtistClick(artistName)
                },
                contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 16.dp)
            )
        }
    }
}

/** Layout from Obsidian Music (https://github.com/Varun7009/Obsidian-Music), GPL-3.0. */
@Composable
private fun RecentRow(
    item: SearchHistoryItem,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // The icon stays visible for as long as there is no picture over it.
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.size(24.dp)
            )
            AsyncImage(
                model = item.artworkUrl.ifEmpty { null },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = item.artist,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Remove",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
