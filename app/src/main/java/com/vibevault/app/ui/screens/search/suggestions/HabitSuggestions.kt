package com.vibevault.app.ui.screens.search.suggestions

import com.vibevault.app.data.stats.ListeningStats
import com.vibevault.app.domain.model.Track

internal const val SUGGESTION_COUNT = 29
private const val SEED_COUNT = 5
private const val SONGS_PER_ARTIST = 3

private val Track.songKey get() = ListeningStats.songKey(title, artist)
private val Track.artistKey get() = ListeningStats.primaryArtist(artist)?.lowercase() ?: artist.trim().lowercase()

/** The first of every list, then the second of every list, and so on. */
private fun <T> List<List<T>>.interleaved(): List<T> =
    (0 until (maxOfOrNull { it.size } ?: 0)).flatMap { i -> mapNotNull { it.getOrNull(i) } }

/** The songs to look for similar ones to: by turns the most played and the latest, one per artist. */
internal fun suggestionSeeds(mostPlayed: List<Track>, latest: List<Track>): List<Track> =
    listOf(mostPlayed, latest).interleaved()
        .filter { it.title.isNotBlank() && it.artist.isNotBlank() && !it.artist.startsWith("Unknown", ignoreCase = true) }
        .distinctBy { it.artistKey }
        .take(SEED_COUNT)

/** The best of every seed's [similar] songs by turns: none twice, none already [heard], no artist taking over. */
internal fun pickSuggestions(similar: List<List<Track>>, heard: List<Track>): List<Track> {
    val seen = heard.mapTo(HashSet()) { it.songKey }
    val perArtist = HashMap<String, Int>()
    return similar.interleaved().filter { track ->
        val fromArtist = perArtist[track.artistKey] ?: 0
        (track.title.isNotBlank() && fromArtist < SONGS_PER_ARTIST && seen.add(track.songKey))
            .also { if (it) perArtist[track.artistKey] = fromArtist + 1 }
    }.take(SUGGESTION_COUNT)
}
