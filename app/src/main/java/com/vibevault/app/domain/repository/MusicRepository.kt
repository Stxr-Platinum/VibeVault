package com.vibevault.app.domain.repository

import com.vibevault.app.domain.model.Track
import kotlinx.coroutines.flow.Flow

/**
 * MusicRepository — Domain-layer interface for music data operations.
 * The data layer implementation coordinates between Room (local) and Supabase (remote).
 */
interface MusicRepository {

    /** Observe all tracks (e.g. from a search or discovery source). */
    fun getAllTracks(): Flow<List<Track>>

    /** Observe liked tracks only. */
    fun getLikedTracks(): Flow<List<Track>>

    /** Observe recently played tracks. */
    fun getRecentlyPlayed(limit: Int = 30): Flow<List<Track>>

    /** Search tracks by title, artist, or album. */
    fun searchTracks(query: String): Flow<List<Track>>

    /** Observe discovery/recommended tracks. */
    fun getDiscoveryTracks(): Flow<List<Track>>

    /** Get similar tracks (Infinite Radio mode). */
    suspend fun getSimilarTracks(track: Track): Result<List<Track>>

    /** Get tracks by artist name. */
    fun getTracksByArtist(artistName: String): Flow<List<Track>>

    /** Spotify's artist page; null when Spotify is not connected or has no answer. */
    suspend fun getSpotifyArtist(nameOrId: String): com.vibevault.app.domain.model.SpotifyArtistPage?

    suspend fun isFollowingOnSpotify(artistId: String): Boolean

    suspend fun setFollowingOnSpotify(artistId: String, following: Boolean): Result<Unit>

    /** Get artist top songs via iTunes API. */
    suspend fun getArtistTopSongs(artistName: String): Result<List<Track>>

    /** Get artist latest albums via iTunes API. */
    suspend fun getArtistLatestAlbums(artistName: String): Result<List<com.vibevault.app.domain.model.Album>>

    /** Search tracks online (using iTunes API for fast, popularity-sorted results). */
    suspend fun searchOnline(query: String): Result<List<Track>>

    /** Toggle like status for a track. */
    suspend fun toggleLike(trackId: String)
    suspend fun toggleLikeTrack(track: Track)

    /** Record that a track was played. */
    suspend fun recordPlay(track: Track)

    /** Purge corrupted placeholder tracks from history. */
    suspend fun purgePlaceholderHistory()

    /** Get system logs. */
    fun getLogs(): Flow<List<com.vibevault.app.data.local.entity.LogEntity>>

    /** Get authenticated devices. */
    fun getDevices(): Flow<List<com.vibevault.app.data.local.entity.DeviceEntity>>

    /** Clear local cache. */
    suspend fun clearLocalData()

    /** Fetch and cache tracks from remote source. */
    suspend fun refreshTracks()

    /** Full synchronization: Fetches user likes and playlists from Supabase. */
    suspend fun syncFromRemote()

    /** Fetches recent history IDs from Supabase and rich metadata from Spotify. */
    suspend fun syncRecentlyPlayed()

    /** Seed the database with mock data for development. */
    suspend fun seedMockData()

    // ── Playlist Operations ────────────────────────────────
    fun getPlaylists(): Flow<List<com.vibevault.app.data.local.entity.PlaylistEntity>>
    fun getPlaylistTracks(playlistId: String): Flow<List<Track>>
    suspend fun getPlaylist(playlistId: String): com.vibevault.app.data.local.entity.PlaylistEntity?
    suspend fun createPlaylist(title: String): String
    suspend fun renamePlaylist(playlistId: String, newTitle: String)
    suspend fun updatePlaylistCover(playlistId: String, coverUrl: String)
    suspend fun deletePlaylist(playlistId: String)
    suspend fun addTrackToPlaylist(playlistId: String, trackId: String)
    /** Many songs at once; their data comes along, so nothing has to be looked up. */
    suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) {}
    suspend fun isTrackInPlaylist(playlistId: String, trackId: String): Boolean
    suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String)

    /** Puts [track] into a Spotify playlist at once here, and then in Spotify and Supabase; other platforms' songs as Spotify's own version where there is one. */
    suspend fun addToSpotifyPlaylist(playlistId: String, track: Track): com.vibevault.app.domain.model.PlaylistAddResult =
        com.vibevault.app.domain.model.PlaylistAddResult.FAILED

    /** Spotify's looping video for [track]; null without one, on any failure and while Spotify is not connected. */
    suspend fun getCanvasUrl(track: Track): String? = null

    /** Sends playlist changes an earlier attempt could not; false when some are left. */
    suspend fun flushPlaylistChanges(): Boolean = true

    fun getSpotifyRecentlyPlayed(): Flow<List<Track>>
    fun getFeaturedPlaylists(): Flow<List<com.vibevault.app.domain.model.Playlist>>
    fun getNewReleases(): Flow<List<Track>>
    fun getTopArtists(): Flow<List<com.vibevault.app.domain.model.Artist>>
    fun getUserSpotifyPlaylists(): Flow<List<com.vibevault.app.domain.model.Playlist>>
    suspend fun getSpotifyPlaylistTracks(playlistId: String): List<Track>
    
    /** Sync Spotify playlists from Spotify API to Supabase. */
    suspend fun backgroundSyncSpotifyPlaylists()
    
    /** Force refresh and sync a single Spotify playlist's metadata and tracks from Supabase + Spotify API; false when neither answered. */
    suspend fun forceRefreshSpotifyPlaylist(playlistId: String): Boolean
    
    fun getBrowseCategories(): Flow<List<com.vibevault.app.domain.model.Category>>
    suspend fun searchSpotifyAll(query: String): Result<com.vibevault.app.domain.model.SpotifySearchResult>
    fun getGlobalTop50(): Flow<List<Track>>

    /** Fetch full album details via YouTube.album and cache offline. */
    suspend fun getAlbumDetails(albumId: String): Result<com.vibevault.app.domain.model.AlbumDetails>

    /** Resolve exact track links (albumId, albumName, artistId, isVideo) from YouTube watch queue. */
    suspend fun resolveTrackLinks(trackId: String): Result<Track>

    /** Observe Room-cached tracks for a non-local playlist or album with zero-latency updates. */
    fun observeCachedPlaylistTracks(playlistId: String): Flow<List<Track>> = kotlinx.coroutines.flow.flowOf(emptyList())

    /** Observe Room-cached metadata for a non-local playlist or album. */
    fun observeCachedPlaylistMeta(playlistId: String): Flow<com.vibevault.app.data.local.entity.PlaylistEntity?> = kotlinx.coroutines.flow.flowOf(null)

    /** Asynchronously sync playlist or album tracks from remote sources into Room without flickering; false when nothing answered. */
    suspend fun syncRemotePlaylistInBackground(playlistId: String): Boolean = true

    /** Sync Replay listening stats with Supabase (`user_replay_stats`). */
    suspend fun syncReplayStats() {}

    /** Single-flight cold-boot stale-while-revalidate synchronization across app data. */
    suspend fun performColdBootSync(force: Boolean = false) {}

}
