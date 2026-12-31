package com.vibevault.app.data.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.vibevault.app.data.local.dao.PlaylistDao
import com.vibevault.app.data.local.dao.LikedSongDao
import com.vibevault.app.data.local.dao.LogDao
import com.vibevault.app.data.remote.PlaylistRemote
import com.vibevault.app.data.remote.dto.LikeDto
import com.vibevault.app.data.remote.dto.PlaylistDto
import com.vibevault.app.data.remote.dto.PlaylistTrackDto
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.spotify.MyspotiRuntime
import com.vibevault.app.domain.repository.MusicRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import java.time.Instant

class SyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface SyncWorkerEntryPoint {
        fun likedSongDao(): LikedSongDao
        fun playlistDao(): PlaylistDao
        fun logDao(): LogDao
        fun postgrest(): Postgrest
        fun playlistRemote(): PlaylistRemote
        fun musicRepository(): MusicRepository
        fun sessionManager(): SessionManager
        fun myspotiRuntime(): MyspotiRuntime
    }

    companion object {
        const val TAG = "SyncWorker"
        const val WORK_NAME = "vv_sync_worker"
    }

    private lateinit var likedSongDao: LikedSongDao
    private lateinit var playlistDao: PlaylistDao
    private lateinit var logDao: LogDao
    private lateinit var postgrest: Postgrest
    private lateinit var playlistRemote: PlaylistRemote
    private lateinit var sessionManager: SessionManager

    override suspend fun doWork(): Result {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            SyncWorkerEntryPoint::class.java
        )
        likedSongDao = entryPoint.likedSongDao()
        playlistDao = entryPoint.playlistDao()
        logDao = entryPoint.logDao()
        postgrest = entryPoint.postgrest()
        playlistRemote = entryPoint.playlistRemote()
        sessionManager = entryPoint.sessionManager()

        val spotifyDone = entryPoint.myspotiRuntime().flushSync() and entryPoint.musicRepository().flushPlaylistChanges()

        val userId = sessionManager.userId ?: return if (spotifyDone) Result.success() else retry()

        return try {
            syncLikes(userId)
            syncPlaylists(userId)
            syncPlaylistTracks()
            syncLogs(userId)
            Log.i(TAG, "Sync completed successfully")
            if (spotifyDone) Result.success() else retry()
        } catch (e: Exception) {
            Log.e(TAG, "Sync failed, will retry", e)
            retry()
        }
    }

    private fun retry(): Result = if (runAttemptCount < 3) Result.retry() else Result.failure()

    private suspend fun syncLikes(userId: String) {
        val unsyncedLikes = likedSongDao.getUnsyncedLikes()
        if (unsyncedLikes.isEmpty()) return

        Log.d(TAG, "Syncing ${unsyncedLikes.size} liked song mutations")

        // In batches: a first import of Spotify's Liked Songs can be thousands.
        for (songs in unsyncedLikes.chunked(100)) {
            postgrest.from("liked_songs").upsert(
                songs.map { song ->
                    LikeDto(
                        userId = userId,
                        trackId = song.id,
                        songTitle = song.title,
                        artist = song.artist,
                        album = song.album,
                        coverUrl = song.albumImageUrl,
                        durationMs = song.durationMs.toInt(),
                        isDeleted = song.isDeleted,
                        clientTimestamp = Instant.ofEpochMilli(song.clientTimestamp).toString()
                    )
                }
            ) {
                onConflict = "user_id, track_id"
            }
            likedSongDao.markSynced(songs.map { it.id })
        }
    }

    private suspend fun syncPlaylists(userId: String) {
        val unsyncedPlaylists = playlistDao.getUnsyncedPlaylists()
        if (unsyncedPlaylists.isEmpty()) return

        playlistRemote.savePlaylists(
            unsyncedPlaylists.map { playlist ->
                PlaylistDto(
                    id = playlist.id,
                    userId = userId,
                    title = playlist.title,
                    description = playlist.description,
                    coverUrl = playlist.coverUrl,
                    trackCount = playlist.trackCount,
                    durationMs = playlist.durationMs,
                    isPublic = playlist.isPublic,
                    isDeleted = playlist.isDeleted,
                    clientTimestamp = Instant.ofEpochMilli(playlist.clientTimestamp).toString()
                )
            }
        )
        playlistDao.markSynced(unsyncedPlaylists.map { it.id })
    }

    private suspend fun syncPlaylistTracks() {
        val unsyncedTracks = playlistDao.getUnsyncedPlaylistTracks()
        for (refs in unsyncedTracks.chunked(500)) {
            playlistRemote.savePlaylistTracks(
                refs.map { ref ->
                    PlaylistTrackDto(
                        playlistId = ref.playlistId,
                        trackId = ref.trackId,
                        sortOrder = ref.sortOrder,
                        songTitle = ref.title,
                        artist = ref.artist,
                        album = ref.album,
                        coverUrl = ref.albumImageUrl,
                        durationMs = ref.durationMs.toInt(),
                        isDeleted = ref.isDeleted,
                        clientTimestamp = Instant.ofEpochMilli(ref.clientTimestamp).toString()
                    )
                }
            )
            refs.groupBy({ it.playlistId }, { it.trackId }).forEach { (playlistId, ids) -> playlistDao.markTracksSynced(playlistId, ids) }
        }
    }

    private suspend fun syncLogs(userId: String) {
        val unsyncedLogs = logDao.getUnsyncedLogs()
        if (unsyncedLogs.isEmpty()) return

        Log.d(TAG, "Syncing ${unsyncedLogs.size} logs to remote")

        for (log in unsyncedLogs) {
            try {
                postgrest.from("logs").insert(
                    mapOf(
                        "user_id" to userId,
                        "action" to log.tag,
                        "event_type" to "debug",
                        "severity" to log.level.lowercase(),
                        "metadata" to mapOf("message" to log.message),
                        "client_timestamp" to java.time.Instant.ofEpochMilli(log.timestamp).toString()
                    )
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to sync individual log", e)
            }
        }
        logDao.markSynced(unsyncedLogs.map { it.id })
    }
}
