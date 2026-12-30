package com.vibevault.app.data.spotify

import com.vibevault.app.domain.model.Track
import java.text.Normalizer

/** Which catalogue a track comes from. */
enum class MediaOrigin { SPOTIFY, JIOSAAVN, YOUTUBE_MUSIC }

private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")

fun isSpotifyId(id: String): Boolean = SPOTIFY_ID.matches(id)

/**
 * The id decides (22 base62 characters is a Spotify id, 11 a YouTube one); [Track.source] is often
 * just "stream" on tracks read back from the database.
 */
val Track.origin: MediaOrigin
    get() = when {
        isSpotifyId(id) -> MediaOrigin.SPOTIFY
        source.contains("saavn", ignoreCase = true) || source.equals("jio", ignoreCase = true) -> MediaOrigin.JIOSAAVN
        else -> MediaOrigin.YOUTUBE_MUSIC
    }

fun Track.isSpotifyOrigin(): Boolean = origin == MediaOrigin.SPOTIFY

/** While Spotify is connected everything but a direct search stays inside its catalogue. */
fun List<Track>.strictSpotifyOnly(connected: Boolean): List<Track> =
    if (connected) filter { it.isSpotifyOrigin() } else this

private val DECORATION = Regex("\\((?:feat|ft|with|official|lyric|audio|video|from)[^)]*\\)|\\[[^]]*]|\\s-\\s(?:remaster|single|radio).*$", RegexOption.IGNORE_CASE)
private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

private fun String.matchKey(): String =
    Normalizer.normalize(replace(DECORATION, " "), Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").lowercase().replace(NOT_WORD, " ").trim()

private fun Track.firstArtist() = artist.split(",", "&", " feat", " ft", " x ", ignoreCase = true).first().matchKey()

/** The same recording as far as names go: equal titles, and one's first artist among the other's. */
fun Track.sameSongAs(other: Track): Boolean {
    if (id == other.id) return true
    val title = title.matchKey()
    if (title.isEmpty() || title != other.title.matchKey()) return false
    val mine = firstArtist()
    val theirs = other.firstArtist()
    return mine.isNotEmpty() && theirs.isNotEmpty() && (theirs in artist.matchKey() || mine in other.artist.matchKey())
}

/**
 * Every track as a Spotify one: kept when it is, else its match from [spotifyPool], else dropped.
 * Untouched when Spotify is not connected.
 */
fun List<Track>.replaceWithSpotifyMatches(spotifyPool: List<Track>, connected: Boolean): List<Track> {
    if (!connected) return this
    val pool = spotifyPool.filter { it.isSpotifyOrigin() }
    return mapNotNull { track -> if (track.isSpotifyOrigin()) track else pool.firstOrNull { it.sameSongAs(track) } }
        .distinctBy { it.id }
}

/**
 * A direct search: Spotify's results first, then only what the other platforms have and Spotify
 * does not. Not connected, [others] come as they are.
 */
fun mergeSearchResultsForSpotify(spotify: List<Track>, others: List<Track>, connected: Boolean): List<Track> {
    if (!connected) return others
    val exclusive = others.filter { other -> !other.isSpotifyOrigin() && spotify.none { it.sameSongAs(other) } }
    return (spotify + exclusive).distinctBy { it.id }
}
