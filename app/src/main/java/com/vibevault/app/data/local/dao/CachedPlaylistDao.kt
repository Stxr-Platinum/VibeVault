package com.vibevault.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.vibevault.app.data.local.entity.CachedPlaylistEntity
import com.vibevault.app.data.local.entity.CachedPlaylistTrackEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CachedPlaylistDao {

    @Query("SELECT * FROM cached_playlists WHERE playlistId = :playlistId LIMIT 1")
    fun observePlaylistMeta(playlistId: String): Flow<CachedPlaylistEntity?>

    @Query("SELECT * FROM cached_playlists WHERE playlistId = :playlistId LIMIT 1")
    suspend fun getPlaylistMeta(playlistId: String): CachedPlaylistEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistMeta(meta: CachedPlaylistEntity)

    @Query("SELECT * FROM cached_playlist_tracks WHERE playlistId = :playlistId ORDER BY sortOrder ASC")
    fun observePlaylistTracks(playlistId: String): Flow<List<CachedPlaylistTrackEntity>>

    @Query("SELECT * FROM cached_playlist_tracks WHERE playlistId = :playlistId ORDER BY sortOrder ASC")
    suspend fun getPlaylistTracks(playlistId: String): List<CachedPlaylistTrackEntity>

    @Query("DELETE FROM cached_playlist_tracks WHERE playlistId = :playlistId")
    suspend fun deletePlaylistTracks(playlistId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylistTracks(tracks: List<CachedPlaylistTrackEntity>)

    @Transaction
    suspend fun replacePlaylistTracksIfChanged(
        playlistId: String,
        tracks: List<CachedPlaylistTrackEntity>
    ): Boolean {
        val existing = getPlaylistTracks(playlistId)
        if (existing == tracks) return false
        deletePlaylistTracks(playlistId)
        if (tracks.isNotEmpty()) {
            insertPlaylistTracks(tracks)
        }
        return true
    }

    @Transaction
    suspend fun upsertPlaylistMetaIfChanged(meta: CachedPlaylistEntity): Boolean {
        val existing = getPlaylistMeta(meta.playlistId)
        // What only the library sync knows stays.
        val next = meta.copy(
            description = meta.description ?: existing?.description,
            ownerId = meta.ownerId ?: existing?.ownerId,
            libraryOrder = meta.libraryOrder ?: existing?.libraryOrder
        )
        if (existing != null && existing.copy(updatedAt = next.updatedAt) == next) return false
        upsertPlaylistMeta(next)
        return true
    }

    // ── Spotify library ────────────────────────────────────

    @Query("SELECT * FROM cached_playlists WHERE libraryOrder IS NOT NULL ORDER BY libraryOrder ASC")
    fun observeLibrary(): Flow<List<CachedPlaylistEntity>>

    @Query("SELECT * FROM cached_playlists WHERE libraryOrder IS NOT NULL ORDER BY libraryOrder ASC")
    suspend fun getLibrary(): List<CachedPlaylistEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaylistMetas(metas: List<CachedPlaylistEntity>)

    @Query("UPDATE cached_playlists SET libraryOrder = NULL WHERE libraryOrder IS NOT NULL")
    suspend fun emptyLibrary()

    @Transaction
    suspend fun replaceLibrary(playlists: List<CachedPlaylistEntity>) {
        emptyLibrary()
        upsertPlaylistMetas(playlists)
        updateTrackCounts()
    }

    @Transaction
    suspend fun importLibrary(playlists: List<CachedPlaylistEntity>) {
        if (getLibrary().isEmpty()) replaceLibrary(playlists)
    }

    /** Playlists nobody opened yet keep the count they came with. */
    @Query(
        """
        UPDATE cached_playlists
        SET trackCount = (SELECT COUNT(*) FROM cached_playlist_tracks t WHERE t.playlistId = cached_playlists.playlistId)
        WHERE playlistId IN (SELECT DISTINCT playlistId FROM cached_playlist_tracks)
        """
    )
    suspend fun updateTrackCounts()

    @Query("SELECT DISTINCT playlistId FROM cached_playlist_tracks")
    suspend fun getPlaylistIdsWithTracks(): List<String>

    /** For playlists without songs so far: one that got some in the meantime keeps those. */
    @Transaction
    suspend fun fillEmptyPlaylists(tracks: List<CachedPlaylistTrackEntity>) {
        val filled = getPlaylistIdsWithTracks().toSet()
        insertPlaylistTracks(tracks.filter { it.playlistId !in filled })
        updateTrackCounts()
    }

    @Query("UPDATE cached_playlists SET coverUrl = :coverUrl WHERE playlistId = :playlistId")
    suspend fun updateCover(playlistId: String, coverUrl: String)

    @Query("DELETE FROM cached_playlists WHERE playlistId = :playlistId")
    suspend fun deletePlaylistMeta(playlistId: String)

    @Transaction
    suspend fun deletePlaylist(playlistId: String) {
        deletePlaylistTracks(playlistId)
        deletePlaylistMeta(playlistId)
    }

    @Query("SELECT * FROM cached_playlist_tracks WHERE trackId = :trackId LIMIT 1")
    suspend fun findTrack(trackId: String): CachedPlaylistTrackEntity?

    @Query("DELETE FROM cached_playlist_tracks WHERE playlistId IN (SELECT playlistId FROM cached_playlists WHERE source = 'spotify')")
    suspend fun clearSpotifyPlaylistTracks()

    @Query("DELETE FROM cached_playlists WHERE source = 'spotify'")
    suspend fun clearSpotifyPlaylistMeta()

    @Transaction
    suspend fun clearAllSpotifyCache() {
        clearSpotifyPlaylistTracks()
        clearSpotifyPlaylistMeta()
    }
}

