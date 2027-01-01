package com.vibevault.app.ui.screens.search

import android.content.Context
import com.music.innertube.models.SongItem
import com.vibevault.app.data.spotify.isSpotifyId
import com.vibevault.app.domain.model.Track
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class SearchHistoryType {
    SONG, VIDEO
}

/** A song played from a search. */
@Serializable
data class SearchHistoryItem(
    val title: String,
    val type: SearchHistoryType,
    val id: String,
    val artist: String = "",
    val artworkUrl: String = "",
    val album: String = "",
    val durationMs: Long = 0,
) {
    fun toTrack() = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumImageUrl = artworkUrl,
        durationMs = durationMs,
        source = if (isSpotifyId(id)) "spotify" else "youtube",
        isVideo = type == SearchHistoryType.VIDEO,
    )
}

fun SongItem.toHistoryItem() = SearchHistoryItem(
    title = title,
    type = if (isVideoSong) SearchHistoryType.VIDEO else SearchHistoryType.SONG,
    id = id,
    artist = artists.joinToString(", ") { it.name },
    artworkUrl = thumbnail,
    album = album?.name.orEmpty(),
    durationMs = (duration ?: 0) * 1000L,
)

private const val MAX_ITEMS = 20
private val json = Json { ignoreUnknownKeys = true }

/** Leaves out what earlier versions also stored: typed words, albums, artists and playlists. */
internal fun decodeSearchHistory(stored: String): List<SearchHistoryItem> =
    runCatching { json.parseToJsonElement(stored).jsonArray }.getOrNull().orEmpty().mapNotNull { entry ->
        runCatching { json.decodeFromJsonElement<SearchHistoryItem>(entry) }.getOrNull()
    }.filter { it.id.isNotBlank() }.distinctBy { it.id }

internal fun List<SearchHistoryItem>.withNewest(item: SearchHistoryItem): List<SearchHistoryItem> =
    (listOf(item) + filter { it.id != item.id }).take(MAX_ITEMS)

@Singleton
class SearchHistoryManager @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("search_history_prefs", Context.MODE_PRIVATE)
    private val key = "recent_queries"

    private val _history = MutableStateFlow(prefs.getString(key, null)?.let(::decodeSearchHistory).orEmpty())
    val history: StateFlow<List<SearchHistoryItem>> = _history.asStateFlow()

    private fun change(edit: (List<SearchHistoryItem>) -> List<SearchHistoryItem>) {
        _history.update(edit)
        prefs.edit().putString(key, json.encodeToString(_history.value)).apply()
    }

    fun add(item: SearchHistoryItem) = change { it.withNewest(item) }

    fun remove(item: SearchHistoryItem) = change { items -> items.filter { it.id != item.id } }

    fun clearHistory() = change { emptyList() }
}
