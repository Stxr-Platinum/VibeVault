package com.vibevault.app.data.spotify

import com.vibevault.app.domain.model.Playlist
import com.vibevault.app.domain.model.Track
import kotlin.math.abs

/** The playlists [accountId] made itself. Followed ones cannot be changed, and an unknown owner counts as someone else. */
fun List<Playlist>.ownedBy(accountId: String?): List<Playlist> =
    if (accountId.isNullOrBlank()) emptyList() else filter { it.ownerId == accountId }

private const val SAME_LENGTH_MS = 5_000L

/** The same recording among search results: equal names, and lengths that agree where both are known. */
fun List<Track>.recordingOf(track: Track): Track? =
    filter { it.sameSongAs(track) && (it.durationMs <= 0 || track.durationMs <= 0 || abs(it.durationMs - track.durationMs) <= SAME_LENGTH_MS) }
        .minByOrNull { abs(it.durationMs - track.durationMs) }

/**
 * One Spotify playlist out of what [spotify] says, its [copy] in Supabase and what is [here]; null for a place that did not answer.
 * Songs Spotify does not have stay as long as the copy has them, and changes still on their way ([added], [removed]) win.
 */
internal fun mergeSpotifyPlaylist(
    spotify: List<Track>?,
    copy: List<Track>?,
    here: List<Track>,
    added: Set<String>,
    removed: Set<String>,
): List<Track> {
    val base = spotify ?: copy ?: return here
    val onlyOurs = (copy ?: here).filterNot { it.isSpotifyOrigin() }
    return (base + onlyOurs + here.filter { it.id in added }).filter { it.id !in removed }.distinctBy { it.id }
}
