package com.vibevault.app.ui.screens.search

import android.content.Context
import com.music.innertube.models.AlbumItem
import com.music.innertube.models.ArtistItem
import com.music.innertube.models.PlaylistItem
import com.music.innertube.models.SongItem
import com.music.innertube.models.YTItem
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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
enum class SearchHistoryType(val label: String) {
    QUERY("Search"), SONG("Song"), VIDEO("Video"), ALBUM("Album"), ARTIST("Artist"), PLAYLIST("Playlist")
}

/** Something searched for, or a result opened from a search. */
@Serializable
data class SearchHistoryItem(
    val title: String,
    val type: SearchHistoryType = SearchHistoryType.QUERY,
    /** Empty for a typed search. */
    val id: String = "",
    val artist: String = "",
    val artworkUrl: String = "",
    val album: String = "",
    val durationMs: Long = 0,
) {
    val key: String get() = "$type:${id.ifEmpty { title.lowercase() }}"
    val subtitle: String get() = if (artist.isBlank()) type.label else "${type.label} • $artist"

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

fun YTItem.toHistoryItem(): SearchHistoryItem = when (this) {
    is SongItem -> SearchHistoryItem(
        title = title,
        type = if (isVideoSong) SearchHistoryType.VIDEO else SearchHistoryType.SONG,
        id = id,
        artist = artists.joinToString(", ") { it.name },
        artworkUrl = thumbnail,
        album = album?.name.orEmpty(),
        durationMs = (duration ?: 0) * 1000L,
    )
    is AlbumItem -> SearchHistoryItem(title, SearchHistoryType.ALBUM, id, artists?.joinToString(", ") { it.name }.orEmpty(), thumbnail)
    is ArtistItem -> SearchHistoryItem(title, SearchHistoryType.ARTIST, id, artworkUrl = thumbnail.orEmpty())
    is PlaylistItem -> SearchHistoryItem(title, SearchHistoryType.PLAYLIST, id, author?.name.orEmpty(), thumbnail.orEmpty())
}

private const val MAX_ITEMS = 20
private val json = Json { ignoreUnknownKeys = true }

/** Also reads the plain words earlier versions stored; an entry that cannot be read is left out. */
internal fun decodeSearchHistory(stored: String): List<SearchHistoryItem> =
    runCatching { json.parseToJsonElement(stored).jsonArray }.getOrNull().orEmpty().mapNotNull { entry ->
        runCatching {
            if (entry is JsonPrimitive) SearchHistoryItem(entry.content) else json.decodeFromJsonElement<SearchHistoryItem>(entry)
        }.getOrNull()
    }.filter { it.title.isNotBlank() }.distinctBy { it.key }

internal fun List<SearchHistoryItem>.withNewest(item: SearchHistoryItem): List<SearchHistoryItem> =
    (listOf(item) + filter { it.key != item.key }).take(MAX_ITEMS)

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

    fun addQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        val item = SearchHistoryItem(trimmed)
        // A repeated search keeps the cover it already has.
        change { items -> items.withNewest(items.firstOrNull { it.key == item.key } ?: item) }
    }

    /** Gives a typed search the cover of its best result. */
    fun setQueryArtwork(query: String, artworkUrl: String) {
        val key = SearchHistoryItem(query.trim()).key
        if (artworkUrl.isBlank() || _history.value.none { it.key == key && it.artworkUrl != artworkUrl }) return
        change { items -> items.map { if (it.key == key) it.copy(artworkUrl = artworkUrl) else it } }
    }

    fun remove(item: SearchHistoryItem) = change { items -> items.filter { it.key != item.key } }

    fun clearHistory() = change { emptyList() }
}
