package com.vibevault.app.data.remote.api

import android.content.Context
import com.music.spotify.Spotify
import com.music.spotify.models.SpotifyAlbum
import com.music.spotify.models.SpotifyArtist
import com.music.spotify.models.SpotifyArtistOverview
import com.music.spotify.models.SpotifyCategory
import com.music.spotify.models.SpotifyImage
import com.music.spotify.models.SpotifyPlaylist
import com.music.spotify.models.SpotifyPlaylistTrack
import com.music.spotify.models.SpotifyTrack
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.remote.dto.*
import com.vibevault.app.data.spotify.Fingerprint
import com.vibevault.app.data.spotify.SpotifyStreamResolver
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import javax.inject.Inject

/** Spotify's own catalogue and account data. Every call fails at once while Spotify is not connected. */
class SpotifyApiService @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: SessionManager,
    private val metadata: SpotifyStreamResolver,
) {
    /** The requests made here show the same browser as the Web Player does. */
    private val identity by lazy { Spotify.userAgent = Fingerprint.of(context).userAgent }

    private suspend fun <T> call(block: suspend () -> Result<T>): Result<T> = withContext(Dispatchers.IO) {
        try {
            if (!sessionManager.isSpotifyConnected.value) throw Spotify.SpotifyException(401, "Spotify is not connected")
            identity
            val first = block()
            if ((first.exceptionOrNull() as? Spotify.SpotifyException)?.statusCode != 401) first
            else if (sessionManager.refreshSpotifyToken() == null) first
            else block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }.also { result -> (result.exceptionOrNull() as? CancellationException)?.let { throw it } }
    }

    suspend fun getUserProfile(): Result<SpotifyUserDto> = call { Spotify.me() }.map { user ->
        SpotifyUserDto(id = user.id, displayName = user.displayName, images = user.images.toDto())
    }

    suspend fun getHomeFeed(facet: String = ""): Result<Spotify.HomeFeed> =
        call { Spotify.home(facet = facet, sectionItemsLimit = 10) }

    suspend fun searchTracks(query: String): Result<SpotifySearchResponse> = call {
        runCatching {
            metadata.resolve("search:tracks:${query.trim().lowercase()}", TRACKS, HOUR) { Spotify.searchTracks(query).getOrThrow() }
        }
    }.map { tracks -> SpotifySearchResponse(tracks = SpotifyTracksResponse(tracks.map { it.toDto() })) }

    suspend fun searchArtists(query: String): Result<List<SpotifyArtistDto>> = call {
        runCatching {
            metadata.resolve("search:artists:${query.trim().lowercase()}", ListSerializer(SpotifyArtist.serializer()), DAY) {
                Spotify.searchArtists(query).getOrThrow()
            }
        }
    }.map { artists -> artists.map { it.toDto() } }

    suspend fun getTrack(trackId: String): Result<SpotifyTrackDto> = call {
        runCatching {
            metadata.resolve("track:$trackId", SpotifyTrack.serializer(), 30 * DAY) { Spotify.track(trackId).getOrThrow() }
        }
    }.map { it.toDto() }

    /** Empty when the song has no Canvas, which is worth remembering too. */
    suspend fun getCanvas(trackId: String): Result<String> = call {
        runCatching {
            metadata.resolve("canvas:$trackId", String.serializer(), DAY) { Spotify.canvas(trackId).getOrThrow().orEmpty() }
        }
    }

    suspend fun artistOverview(artistId: String): Result<SpotifyArtistOverview> = call {
        runCatching {
            metadata.resolve("artistpage:$artistId", SpotifyArtistOverview.serializer(), DAY) { Spotify.artistOverview(artistId).getOrThrow() }
        }
    }

    suspend fun getAlbumTracks(albumId: String): Result<List<SpotifyTrackDto>> = call {
        runCatching {
            metadata.resolve("album:$albumId", TRACKS, 7 * DAY) { Spotify.albumTracks(albumId).getOrThrow() }
        }
    }.map { tracks -> tracks.map { it.toDto() } }

    /** The songs of Spotify's own radio for [seedId]; when it has none, its artist's top songs. */
    suspend fun getRecommendations(seedId: String?): Result<List<SpotifyTrackDto>> {
        if (seedId == null) return Result.success(emptyList())
        val radio = call { Spotify.radioPlaylist(seedId) }
            .mapCatching { playlist -> call { Spotify.playlistTracks(playlist, limit = 50) }.getOrThrow() }
            .map { page -> page.items.mapNotNull { row -> row.track?.takeIf { it.isSong() }?.toDto() } }
        if (!radio.getOrNull().isNullOrEmpty()) return radio
        return getTrack(seedId).mapCatching { track ->
            val artist = track.artists.firstOrNull()?.id?.takeIf { it.isNotBlank() } ?: return@mapCatching emptyList()
            val overview = artistOverview(artist).getOrThrow()
            val related = coroutineScope {
                overview.relatedArtists.take(5).map { async { artistOverview(it.id).getOrNull()?.topTracks?.take(3).orEmpty() } }.awaitAll()
            }
            (overview.topTracks.take(5) + related.flatten()).filter { it.id != seedId }.distinctBy { it.id }.map { it.toDto() }
        }
    }

    suspend fun getRecentlyPlayed(): Result<List<SpotifyTrackDto>> =
        call { Spotify.recentlyPlayed() }.map { tracks -> tracks.map { it.toDto() } }

    suspend fun getFeaturedPlaylists(): Result<List<SpotifyPlaylistDto>> = getHomeFeed().map { feed ->
        feed.sections.flatMap { section ->
            section.items.filterIsInstance<Spotify.HomeCard.Playlist>()
                .filter { it.uri.startsWith("spotify:playlist:") }
                .map { card ->
                    SpotifyPlaylistDto(
                        id = card.id,
                        name = card.name,
                        description = section.title,
                        images = listOf(SpotifyImageDto(url = card.imageUrl)),
                        owner = SpotifyUserDto(id = "", displayName = card.subtitle.ifBlank { "Spotify" }),
                    )
                }
        }.distinctBy { it.id }
    }

    suspend fun getNewReleases(): Result<List<SpotifyAlbumDto>> = call { Spotify.newReleases() }.map { albums -> albums.map { it.toDto() } }

    suspend fun getTopArtists(): Result<List<SpotifyArtistDto>> = call { Spotify.topContent() }.map { top -> top.artists.map { it.toDto() } }

    suspend fun getBrowseCategories(): Result<List<SpotifyCategory>> = call {
        runCatching {
            metadata.resolve("browse", ListSerializer(SpotifyCategory.serializer()), DAY) { Spotify.browseCategories().getOrThrow() }
        }
    }

    suspend fun getUserPlaylists(): Result<List<SpotifyPlaylistDto>> = allPages(50) { limit, offset ->
        Spotify.myPlaylists(limit = limit, offset = offset).map { Page(it.items, it.total) }
    }.map { playlists: List<SpotifyPlaylist> ->
        playlists.map { playlist ->
            SpotifyPlaylistDto(
                id = playlist.id,
                name = playlist.name,
                description = playlist.description,
                images = playlist.images.toDto(),
                owner = playlist.owner?.let { SpotifyUserDto(id = it.id, displayName = it.displayName) },
            )
        }
    }

    suspend fun getPlaylistTracks(playlistId: String): Result<List<SpotifyPlaylistItemDto>> = playlistRows(playlistId).map { rows ->
        rows.mapNotNull { row ->
            val track = row.track?.toDto() ?: return@mapNotNull null
            SpotifyPlaylistItemDto(track = track, item = track)
        }
    }

    /** The account's Liked Songs, newest first. */
    suspend fun getLikedSongs(offset: Int, limit: Int = 50): Result<List<SpotifyTrackDto>> =
        call { Spotify.likedSongs(limit = limit, offset = offset) }.map { page -> page.items.filter { it.track.isSong() }.map { it.track.toDto() } }

    suspend fun isFollowing(artistId: String): Result<Boolean> = call { Spotify.isFollowing(artistId) }

    suspend fun setFollowing(artistId: String, following: Boolean): Result<Unit> = call { Spotify.setFollowing(artistId, following) }

    suspend fun setSaved(trackId: String, saved: Boolean): Result<Unit> = call { Spotify.setSaved(listOf(trackId), saved) }

    suspend fun addToPlaylist(playlistId: String, trackId: String): Result<Unit> = call { Spotify.addToPlaylist(playlistId, listOf(trackId)) }

    suspend fun playlistContains(playlistId: String, trackId: String): Result<Boolean> =
        playlistRows(playlistId).map { rows -> rows.any { it.track?.id == trackId } }

    /** Takes every copy of the song out of the playlist. */
    suspend fun removeFromPlaylist(playlistId: String, trackId: String): Result<Unit> = playlistRows(playlistId).mapCatching { rows ->
        val uids = rows.filter { it.track?.id == trackId }.mapNotNull { it.uid }
        if (uids.isNotEmpty()) call { Spotify.removeFromPlaylist(playlistId, uids) }.getOrThrow()
    }

    private suspend fun playlistRows(playlistId: String): Result<List<SpotifyPlaylistTrack>> = allPages(100) { limit, offset ->
        Spotify.playlistTracks(playlistId, limit = limit, offset = offset).map { Page(it.items, it.total) }
    }

    private class Page<T>(val items: List<T>, val total: Int)

    private suspend fun <T> allPages(limit: Int, page: suspend (limit: Int, offset: Int) -> Result<Page<T>>): Result<List<T>> {
        val all = mutableListOf<T>()
        var offset = 0
        while (true) {
            val next = call { page(limit, offset) }.getOrElse { return Result.failure(it) }
            all += next.items
            offset += limit
            if (offset >= next.total || next.items.isEmpty()) return Result.success(all)
        }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR
        val TRACKS = ListSerializer(SpotifyTrack.serializer())
    }
}

private fun SpotifyTrack.isSong() = uri?.startsWith("spotify:track:") == true

private fun List<SpotifyImage>.toDto() = map { SpotifyImageDto(url = it.url, height = it.height, width = it.width) }

private fun SpotifyArtist.toDto() = SpotifyArtistDto(id = id, name = name, images = images.toDto())

private fun SpotifyAlbum.toDto() = SpotifyAlbumDto(
    id = id,
    name = name,
    images = images.toDto(),
    artists = artists.map { SpotifyArtistDto(id = it.id ?: "", name = it.name) },
)

internal fun SpotifyTrack.toDto() = SpotifyTrackDto(
    id = id,
    name = name,
    artists = artists.map { SpotifyArtistDto(id = it.id ?: "", name = it.name) },
    album = album?.let { SpotifyAlbumDto(id = it.id, name = it.name, images = it.images.toDto()) },
    durationMs = durationMs.toLong(),
)
