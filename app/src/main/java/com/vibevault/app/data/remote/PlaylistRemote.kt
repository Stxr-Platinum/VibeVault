package com.vibevault.app.data.remote

import com.vibevault.app.data.remote.dto.LikeDto
import com.vibevault.app.data.remote.dto.PlaylistDto
import com.vibevault.app.data.remote.dto.PlaylistTrackDto
import com.vibevault.app.data.remote.dto.SupabaseSpotifyPlaylistDto
import com.vibevault.app.data.remote.dto.SupabaseSpotifyPlaylistTrackDto
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.query.filter.PostgrestFilterBuilder
import javax.inject.Inject
import javax.inject.Singleton

/** Supabase's library rows, read and written in batches: the number of requests does not grow with the number of playlists. */
@Singleton
class PlaylistRemote @Inject constructor(private val postgrest: Postgrest) {

    suspend fun likes(userId: String): List<LikeDto> = allRows("liked_songs", "track_id") { eq("user_id", userId) }

    suspend fun playlists(userId: String): List<PlaylistDto> = allRows("playlists", "id") { eq("user_id", userId) }

    suspend fun playlistTracks(playlistIds: Collection<String>): List<PlaylistTrackDto> =
        playlistIds.chunked(IDS_PER_REQUEST).flatMap { ids ->
            allRows("playlist_tracks", "playlist_id", "track_id") { isIn("playlist_id", ids) }
        }

    suspend fun savePlaylists(rows: List<PlaylistDto>) = rows.chunked(ROWS_PER_WRITE).forEach { chunk ->
        postgrest.from("playlists").upsert(chunk) { defaultToNull = false }
    }

    suspend fun savePlaylistTracks(rows: List<PlaylistTrackDto>) = rows.chunked(ROWS_PER_WRITE).forEach { chunk ->
        postgrest.from("playlist_tracks").upsert(chunk) {
            onConflict = "playlist_id, track_id"
            defaultToNull = false
        }
    }

    suspend fun spotifyPlaylists(userId: String): List<SupabaseSpotifyPlaylistDto> =
        allRows("spotify_playlists", "playlist_id") { eq("user_id", userId) }

    suspend fun spotifyTracks(userId: String, playlistIds: Collection<String>): List<SupabaseSpotifyPlaylistTrackDto> =
        playlistIds.chunked(IDS_PER_REQUEST).flatMap { ids ->
            allRows("spotify_playlist_tracks", "playlist_id", "position", "spotify_track_id") {
                eq("user_id", userId)
                isIn("playlist_id", ids)
            }
        }

    suspend fun saveSpotifyPlaylists(rows: List<SupabaseSpotifyPlaylistDto>) = rows.chunked(ROWS_PER_WRITE).forEach { chunk ->
        postgrest.from("spotify_playlists").upsert(chunk) {
            onConflict = "user_id, playlist_id"
            defaultToNull = false
        }
    }

    suspend fun deleteSpotifyPlaylists(userId: String, playlistIds: Collection<String>) =
        playlistIds.chunked(IDS_PER_REQUEST).forEach { ids ->
            postgrest.from("spotify_playlists").delete {
                filter {
                    eq("user_id", userId)
                    isIn("playlist_id", ids)
                }
            }
        }

    suspend fun saveSpotifyTracks(rows: List<SupabaseSpotifyPlaylistTrackDto>) = rows.chunked(ROWS_PER_WRITE).forEach { chunk ->
        postgrest.from("spotify_playlist_tracks").upsert(chunk) {
            onConflict = "user_id, playlist_id, spotify_track_id"
            defaultToNull = false
        }
    }

    suspend fun deleteSpotifyTracks(userId: String, playlistId: String, trackIds: Collection<String>) =
        trackIds.chunked(IDS_PER_REQUEST).forEach { ids ->
            postgrest.from("spotify_playlist_tracks").delete {
                filter {
                    eq("user_id", userId)
                    eq("playlist_id", playlistId)
                    isIn("spotify_track_id", ids)
                }
            }
        }

    /** Supabase cuts every answer at [PAGE] rows without saying so. */
    private suspend inline fun <reified T : Any> allRows(
        table: String,
        vararg orderBy: String,
        crossinline where: PostgrestFilterBuilder.() -> Unit,
    ): List<T> {
        val rows = mutableListOf<T>()
        do {
            val page = postgrest.from(table).select {
                filter { where() }
                orderBy.forEach { order(it, Order.ASCENDING) }
                range(rows.size.toLong(), rows.size + PAGE - 1L)
            }.decodeList<T>()
            rows += page
        } while (page.size == PAGE)
        return rows
    }

    private companion object {
        const val PAGE = 1000
        /** Ids go into the address, which has a length limit. */
        const val IDS_PER_REQUEST = 100
        const val ROWS_PER_WRITE = 500
    }
}
