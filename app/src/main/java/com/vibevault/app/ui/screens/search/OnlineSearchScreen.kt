package com.vibevault.app.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.innertube.models.YTItem
import com.vibevault.app.domain.model.Track
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.components.songListSkeleton
import com.vibevault.app.ui.viewmodel.OnlineSearchViewModel

/** [onEditQuery] goes back to typing with the words kept, [onNewQuery] with an empty bar. */
@Composable
fun OnlineSearchScreen(
    query: String,
    onBack: () -> Unit,
    onEditQuery: () -> Unit,
    onNewQuery: () -> Unit,
    onTrackClick: (String, List<Track>) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onArtistClick: (String) -> Unit,
    playback: RowPlayback,
    onSwipeToQueue: ((Track) -> Unit)? = null,
    viewModel: OnlineSearchViewModel = hiltViewModel()
) {
    val filter by viewModel.filter.collectAsState()
    val filterKey = filter?.value ?: "all"
    val page = viewModel.viewStateMap[filterKey]
    val summary = viewModel.summaryPage
    val row: @Composable (YTItem) -> Unit = { item ->
        SearchRow(item, playback, onTrackClick, onPlaylistClick, onArtistClick, onSwipeToQueue, viewModel::rememberPlayed)
    }

    Scaffold(
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            Spacer(modifier = Modifier.height(16.dp))
            TextField(
                value = query,
                onValueChange = {},
                readOnly = true,
                enabled = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .clickable(onClick = onEditQuery),
                leadingIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = MaterialTheme.colorScheme.onSurface)
                    }
                },
                trailingIcon = {
                    IconButton(onClick = onNewQuery) {
                        Icon(Icons.Default.Close, contentDescription = "Clear", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                colors = TextFieldDefaults.colors(
                    disabledContainerColor = Color(0xFF1A1A1A),
                    disabledTextColor = MaterialTheme.colorScheme.onSurface,
                    disabledIndicatorColor = Color.Transparent
                ),
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge
            )

            SearchFilterTabs(filter) { viewModel.filter.value = it }

            LazyColumn(
                // Every chip starts at its own top.
                state = key(filterKey) { androidx.compose.foundation.lazy.rememberLazyListState() },
                contentPadding = PaddingValues(bottom = LocalBottomBarPadding.current + 16.dp)
            ) {
                val loaded = if (filter == null) summary != null else page != null
                when {
                    !loaded && viewModel.failed[filterKey] == true -> item(key = "failed") {
                        SearchMessage("Couldn't search right now. Check your connection.", onRetry = viewModel::retry)
                    }
                    !loaded -> songListSkeleton(count = 8)
                    filter == null && summary != null -> {
                        val top = summary.topMatch()
                        if (top == null) {
                            item(key = "empty") { SearchMessage("No results found") }
                        } else {
                            item(key = "top_match") {
                                SearchHeading("Top Match")
                                TopMatchCard(top, playback, onTrackClick, onPlaylistClick, onArtistClick, viewModel::rememberPlayed)
                            }
                        }
                        summary.sections().forEach { section ->
                            item(key = "heading_${section.title}") {
                                SearchHeading(section.title, onSeeAll = { viewModel.filter.value = section.filter })
                            }
                            resultRows(section.title, section.items, row)
                        }
                    }
                    page != null && page.items.isEmpty() -> item(key = "empty") { SearchMessage("No results found") }
                    page != null -> {
                        resultRows(filterKey, page.items, row)
                        if (page.continuation != null) {
                            item(key = "more") {
                                if (viewModel.moreFailed) {
                                    TextButton(onClick = viewModel::loadMore, modifier = Modifier.fillMaxWidth()) { Text("Couldn't load more. Try again") }
                                } else {
                                    LaunchedEffect(page.continuation) { viewModel.loadMore() }
                                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.resultRows(section: String, items: List<YTItem>, row: @Composable (YTItem) -> Unit) {
    itemsIndexed(items, key = { _, item -> "${section}_${item.id}" }) { index, item ->
        row(item)
        if (index < items.lastIndex) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 86.dp, end = 20.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
            )
        }
    }
}
