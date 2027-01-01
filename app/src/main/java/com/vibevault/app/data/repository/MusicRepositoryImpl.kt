package com.vibevault.app.data.repository

import android.content.Context
import android.util.Log
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.local.dao.*
import com.vibevault.app.data.local.entity.*
import com.vibevault.app.data.mapper.*
import com.music.spotify.models.SpotifyAlbum
import com.music.spotify.models.SpotifyArtistOverview
import com.music.spotify.models.SpotifyImage
import com.vibevault.app.data.remote.PlaylistRemote
import com.vibevault.app.data.remote.api.SpotifyApiService
import com.vibevault.app.data.remote.api.toDto
import com.vibevault.app.data.remote.dto.*
import com.vibevault.app.data.spotify.MyspotiRuntime
import com.vibevault.app.data.spotify.SpotifySyncQueue
import com.vibevault.app.data.spotify.SpotifyWrite
import com.vibevault.app.data.spotify.isSpotifyId
import com.vibevault.app.data.spotify.mergeSearchResultsForSpotify
import com.vibevault.app.data.spotify.mergeSpotifyPlaylist
import com.vibevault.app.data.spotify.recordingOf
import com.vibevault.app.data.spotify.sameSongAs
import com.vibevault.app.data.sync.SyncScheduler
import com.vibevault.app.domain.model.Track
import com.vibevault.app.domain.repository.MusicRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.postgrest.from
import com.vibevault.app.data.stats.ListeningStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.*
import com.vibevault.app.domain.model.*
import com.vibevault.app.player.queue.filterDiverseCharacteristics
import com.vibevault.app.extensions.toTrack
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MusicRepositoryImpl — Implementation of MusicRepository.
 * Coordinates between Spotify (source), Supabase (sync), and Room (local).
 */
@Singleton

class MusicRepositoryImpl @Inject constructor(
    private val likedSongDao: LikedSongDao,
    private val playlistDao: PlaylistDao,
    private val deviceDao: DeviceDao,
    private val historyDao: HistoryDao,
    private val logDao: LogDao,
    private val cachedPlaylistDao: CachedPlaylistDao,
    private val postgrest: Postgrest,
    private val playlistRemote: PlaylistRemote,
    private val spotifyApi: SpotifyApiService,
    private val syncScheduler: SyncScheduler,
    private val sessionManager: SessionManager,
    private val spotifyRuntime: MyspotiRuntime,
    @ApplicationContext context: Context
) : MusicRepository {

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val coldBootSyncCompleted = AtomicBoolean(false)
    private val coldBootSyncMutex = Mutex()
    private val replayUpsertMutex = Mutex()

    init {
        ListeningStats.setSyncListener { month, entry ->
            val userId = sessionManager.userId ?: return@setSyncListener
            if (entry.ms < 60_000L || entry.plays <= 0) return@setSyncListener
            repoScope.launch {
                replayUpsertMutex.withLock {
                    try {
                        val dto = UserReplayStatDto(
                            userId = userId,
                            month = month,
                            songId = entry.id.ifBlank { "${entry.title}::${entry.artist}" },
                            songTitle = entry.title,
                            artist = entry.artist,
                            album = entry.album,
                            coverUrl = entry.art,
                            durationMs = entry.durationMs,
                            playedMs = entry.ms,
                            playCount = entry.plays,
                            lastPlayedAt = java.time.Instant.ofEpochMilli(
                                entry.last.takeIf { it > 0L } ?: System.currentTimeMillis()
                            ).toString()
                        )
                        postgrest.from("user_replay_stats").upsert(dto) {
                            onConflict = "user_id,month,song_id"
                        }
                    } catch (e: Exception) {
                        Log.w("MusicRepo", "Background Replay stats upsert failed (offline?)", e)
                    }
                }
            }
        }
    }

    override fun getAllTracks(): Flow<List<Track>> = 
        likedSongDao.getAllLikedSongs().map { entities -> 
            entities.filter { !it.isDeleted }.map { it.toDomain() } 
        }

    override fun getLikedTracks(): Flow<List<Track>> = 
        likedSongDao.getAllLikedSongs().map { entities -> 
            entities.filter { !it.isDeleted }.map { it.toDomain() } 
        }

    override fun getRecentlyPlayed(limit: Int): Flow<List<Track>> = 
        historyDao.getRecentHistory().map { entities ->
            entities.filter { entity ->
                entity.title.isNotBlank() &&
                    !entity.title.startsWith("Track ") &&
                    entity.title != "Unknown" &&
                    entity.title != "Loading..."
            }.distinctBy { entity ->
                val cleanTitle = entity.title.trim().lowercase()
                val cleanArtist = entity.artist.trim().lowercase()
                if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty()) {
                    "$cleanTitle::$cleanArtist"
                } else {
                    entity.trackId
                }
            }.take(limit).map { entity ->
                Track(
                    id = entity.trackId,
                    title = entity.title,
                    artist = entity.artist,
                    album = entity.album.ifEmpty { "Unknown" },
                    albumImageUrl = entity.albumImageUrl,
                    durationMs = 0,
                    playedAt = entity.playedAt
                )
            }
        }

    override fun getLogs(): Flow<List<LogEntity>> = logDao.getRecentLogs()

    // ── Spotify catalogue: the only source outside a direct search while Spotify is connected ──

    private val spotifyConnected: Boolean get() = sessionManager.isSpotifyConnected.value

    private suspend fun List<SpotifyTrackDto>.toTracks(): List<Track> {
        val likedIds = likedSongDao.getLikedSongIds().toSet()
        return mapNotNull { dto ->
            val id = dto.id?.takeIf(::isSpotifyId) ?: return@mapNotNull null
            Track(
                id = id,
                title = dto.name,
                artist = dto.artists.joinToString(", ") { it.name }.ifBlank { "Unknown" },
                album = dto.album?.name.orEmpty(),
                albumImageUrl = dto.album?.images?.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }?.url.orEmpty(),
                durationMs = dto.durationMs,
                isLiked = id in likedIds,
                source = "spotify"
            )
        }
    }

    private suspend fun spotifySearch(query: String): List<Track> =
        spotifyApi.searchTracks(query).getOrNull()?.tracks?.items.orEmpty().toTracks()

    /** For anything the app picks by itself: Spotify's answer and nothing else while it is connected. */
    private suspend fun catalogueSearch(query: String): Result<List<Track>> =
        if (spotifyConnected) Result.success(spotifySearch(query)) else searchOnline(query)

    private suspend fun spotifyArtist(nameOrId: String): SpotifyArtistOverview? {
        val id = if (isSpotifyId(nameOrId)) nameOrId else {
            val found = spotifyApi.searchArtists(nameOrId).getOrNull().orEmpty()
            (found.firstOrNull { it.name.equals(nameOrId, ignoreCase = true) } ?: found.firstOrNull())?.id ?: return null
        }
        return spotifyApi.artistOverview(id).getOrNull()
    }

    override suspend fun getSpotifyArtist(nameOrId: String): SpotifyArtistPage? {
        if (!spotifyConnected) return null
        val page = spotifyArtist(nameOrId) ?: return null
        val artistName = page.artist.name.ifBlank { nameOrId }
        fun SpotifyAlbum.toRelease() = ArtistRelease(
            com.vibevault.app.domain.model.Album(
                id = "album:$name::${artists.firstOrNull()?.name?.ifBlank { null } ?: artistName}",
                title = name,
                artist = artists.joinToString(", ") { it.name }.ifBlank { artistName },
                coverUrl = images.largest(),
                releaseDate = releaseDate.orEmpty().take(10),
            ),
            type.uppercase(),
        )
        val avatar = page.artist.images.largest()
        val releases = (listOfNotNull(page.latest) + page.albums + page.discography)
            .distinctBy { it.id }.map { it.toRelease() }.sortedByDescending { it.album.releaseDate }
        return SpotifyArtistPage(
            id = page.artist.id,
            name = artistName,
            verified = page.verified,
            monthlyListeners = page.monthlyListeners,
            biography = page.biography?.let { androidx.core.text.HtmlCompat.fromHtml(it, androidx.core.text.HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }.orEmpty(),
            headerImage = page.headerImages.largest().ifBlank { avatar },
            avatarImage = avatar,
            topTracks = page.topTracks.map { it.toDto() }.toTracks().map { if (it.albumImageUrl.isBlank()) it.copy(albumImageUrl = avatar) else it },
            playCounts = page.playCounts,
            latest = page.latest?.toRelease() ?: releases.firstOrNull(),
            releases = releases,
            appearsOn = page.appearsOn.map { it.toRelease() },
            playlists = page.playlists.map { ArtistPlaylist(it.id, it.name, it.owner?.displayName.orEmpty(), it.images.largest()) },
            relatedArtists = page.relatedArtists.map { Artist(id = it.name, name = it.name, imageUrl = it.images.largest()) },
        )
    }

    private fun List<SpotifyImage>.largest(): String = maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }?.url.orEmpty()

    override suspend fun isFollowingOnSpotify(artistId: String): Boolean = spotifyApi.isFollowing(artistId).getOrDefault(false)

    override suspend fun setFollowingOnSpotify(artistId: String, following: Boolean): Result<Unit> = spotifyApi.setFollowing(artistId, following)

    /** Emits again when Spotify is connected or disconnected. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> bySource(spotify: suspend () -> T, other: Flow<T>): Flow<T> =
        sessionManager.isSpotifyConnected.flatMapLatest { connected -> if (connected) flow { emit(spotify()) } else other }

    override fun getDevices(): Flow<List<DeviceEntity>> = deviceDao.getAllDevices()

    override fun searchTracks(query: String): Flow<List<Track>> = flow {
        // 1. Emit local results first (from liked songs)
        val localResults = likedSongDao.searchLikedSongs("%$query%")
        val localDomain = localResults.map { it.toDomain() }
        emit(localDomain)

        // 2. Fetch from Spotify and emit
        if (query.length >= 2 && spotifyConnected) {
            val remoteTracks = spotifySearch(query)
            if (remoteTracks.isNotEmpty()) emit(mergeSearchResultsForSpotify(remoteTracks, localDomain, connected = true))
        }
    }

    override suspend fun searchOnline(query: String): Result<List<Track>> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val searchQuery = query.trim()
                if (searchQuery.isEmpty()) return@withContext Result.success(emptyList())
                if (spotifyConnected) {
                    val found = spotifySearch(searchQuery)
                    if (found.isNotEmpty()) return@withContext Result.success(found)
                }

                Log.d("SearchDebug", "Searching iTunes for: $searchQuery")
                val url = java.net.URL("https://itunes.apple.com/search?term=${java.net.URLEncoder.encode(searchQuery, "UTF-8")}&entity=song&limit=25")
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().readText()
                    val json = org.json.JSONObject(response)
                    val results = json.optJSONArray("results") ?: org.json.JSONArray()
                    
                    val tracks = mutableListOf<Track>()
                    val likedIds = likedSongDao.getLikedSongIds().toSet()
                    
                    for (i in 0 until results.length()) {
                        val song = results.getJSONObject(i)
                        
                        val songId = song.optInt("trackId", 0).toString()
                        if (songId == "0") continue
                        
                        val title = song.optString("trackName", "Unknown Title")
                        val artist = song.optString("artistName", "Unknown Artist")
                        val album = song.optString("collectionName", "")
                        val coverUrl = song.optString("artworkUrl100", "").replace("100x100bb", "600x600bb")
                        val durationMs = song.optLong("trackTimeMillis", 0L)
                        
                        tracks.add(Track(
                            id = songId,
                            title = title,
                            artist = artist,
                            album = album,
                            albumImageUrl = coverUrl,
                            audioUrl = "", // StreamResolver handles this
                            durationMs = durationMs,
                            isLiked = likedIds.contains(songId),
                            source = "itunes"
                        ))
                    }
                    Result.success(tracks)
                } else {
                    Result.failure(Exception("iTunes API error: ${connection.responseCode}"))
                }
            } catch (e: Exception) {
                Log.e("SearchDebug", "iTunes search failed", e)
                Result.failure(e)
            }
        }
    }

    override suspend fun getArtistTopSongs(artistName: String): Result<List<Track>> {
        if (spotifyConnected) {
            return Result.success(spotifyArtist(artistName)?.topTracks?.map { it.toDto() }.orEmpty().toTracks())
        }
        return searchOnline(artistName).map { tracks -> 
            tracks.filter { it.artist.contains(artistName, ignoreCase = true) }.take(10) 
        }
    }

    override suspend fun getArtistLatestAlbums(artistName: String): Result<List<com.vibevault.app.domain.model.Album>> {
        if (spotifyConnected) {
            val overview = spotifyArtist(artistName)
            return Result.success(overview?.albums.orEmpty().map { album ->
                com.vibevault.app.domain.model.Album(
                    id = "album:${album.name}::${overview?.artist?.name.orEmpty()}",
                    title = album.name,
                    artist = album.artists.joinToString(", ") { it.name }.ifBlank { overview?.artist?.name.orEmpty() },
                    coverUrl = album.images.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }?.url.orEmpty(),
                    releaseDate = album.releaseDate.orEmpty().take(4)
                )
            })
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val encodedQuery = java.net.URLEncoder.encode(artistName, "UTF-8")
                val url = java.net.URL("https://itunes.apple.com/search?term=$encodedQuery&entity=album&limit=20")
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 5000
                connection.readTimeout = 5000

                if (connection.responseCode == 200) {
                    val response = connection.inputStream.bufferedReader().use { it.readText() }
                    val jsonResponse = org.json.JSONObject(response)
                    val results = jsonResponse.optJSONArray("results")
                    
                    val albums = mutableListOf<com.vibevault.app.domain.model.Album>()
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val albumObj = results.optJSONObject(i) ?: continue
                            
                            val albumId = albumObj.optString("collectionId", "")
                            val title = albumObj.optString("collectionName", "Unknown")
                            val artist = albumObj.optString("artistName", "Unknown")
                            
                            if (!artist.contains(artistName, ignoreCase = true)) continue

                            var coverUrl = albumObj.optString("artworkUrl100", "")
                            if (coverUrl.isNotEmpty()) {
                                coverUrl = coverUrl.replace("100x100bb", "600x600bb")
                            }
                            
                            var releaseDate = albumObj.optString("releaseDate", "")
                            if (releaseDate.isNotEmpty()) {
                                releaseDate = releaseDate.substring(0, 4) // Just get the year for simplicity, or format it
                            }
                            
                            albums.add(com.vibevault.app.domain.model.Album(
                                id = "album:${title}::${artist}", // Keep consistent with existing album routing
                                title = title,
                                artist = artist,
                                coverUrl = coverUrl,
                                releaseDate = releaseDate
                            ))
                        }
                    }
                    Result.success(albums.sortedByDescending { it.releaseDate })
                } else {
                    Result.failure(Exception("iTunes API error: ${connection.responseCode}"))
                }
            } catch (e: Exception) {
                Log.e("SearchDebug", "iTunes album search failed", e)
                Result.failure(e)
            }
        }
    }

    override fun getDiscoveryTracks(): Flow<List<Track>> = flow {
        Log.d("SpotifyDebug", "MusicRepo: getDiscoveryTracks called")
        val recentLikedIds: List<String> = likedSongDao.getRecentLikedIds()
        val seedId: String? = recentLikedIds.firstOrNull()
        Log.d("SpotifyDebug", "MusicRepo: Seed ID for recommendations = $seedId")

        var discoveryTracks: List<Track> = emptyList()

        if (!seedId.isNullOrBlank()) {
            try {
                val seedTrack = Track(id = seedId, title = "", artist = "", album = "", albumImageUrl = "", durationMs = 0L)
                val similarResult = getSimilarTracks(seedTrack).getOrNull()
                if (!similarResult.isNullOrEmpty()) {
                    discoveryTracks = similarResult
                    Log.d("SpotifyDebug", "MusicRepo: Found ${discoveryTracks.size} discovery tracks from seed $seedId")
                }
            } catch (e: Exception) {
                Log.w("SpotifyDebug", "MusicRepo: Failed to fetch similar tracks for seed $seedId", e)
            }
        }

        if (discoveryTracks.isEmpty()) {
            val trendingResult = catalogueSearch("trending hits").getOrNull()
            if (!trendingResult.isNullOrEmpty()) {
                discoveryTracks = trendingResult.take(15)
                Log.d("SpotifyDebug", "MusicRepo: Found ${discoveryTracks.size} discovery tracks from trending search")
            }
        }

        if (discoveryTracks.isNotEmpty()) {
            emit(discoveryTracks)
        } else {
            val mockTracks = listOf(
                Track(id = "3B54sVLJ402zHx6TmEte1Z", title = "Starlight", artist = "Muse", album = "Black Holes", albumImageUrl = "https://i.scdn.co/image/ab67616d0000b2738c82eb57fcd88147ea4dd302", durationMs = 239000, source = "youtube"),
                Track(id = "7MXVkk9YMqqclZ63nXGIRC", title = "Starboy", artist = "The Weeknd", album = "Starboy", albumImageUrl = "https://i.scdn.co/image/ab67616d0000b2734718e2b124f79258be7bc452", durationMs = 230000, source = "youtube"),
                Track(id = "7BKLCZ1jbUBVqRi2FVlTVw", title = "Closer", artist = "The Chainsmokers", album = "Collage EP", albumImageUrl = "https://i.scdn.co/image/ab67616d0000b273d40cc1cb1703e83b8a13539a", durationMs = 244000, source = "youtube"),
                Track(id = "5HCyWlXZPP0y6Gqq8TgA20", title = "Stay", artist = "The Kid LAROI", album = "F*CK LOVE 3", albumImageUrl = "https://i.scdn.co/image/ab67616d0000b27386c8f94d30e386a604246820", durationMs = 141000, source = "youtube"),
                Track(id = "37BZB0z9T8Xu7U3e65qxFy", title = "Save Your Tears", artist = "The Weeknd", album = "After Hours", albumImageUrl = "https://i.scdn.co/image/ab67616d0000b2738863bc11d2aa12b54f5aeb36", durationMs = 215000, source = "youtube")
            )
            emit(mockTracks)
        }
    }

    override suspend fun getSimilarTracks(track: Track): Result<List<Track>> {
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val trackId = track.id
            if (spotifyConnected) {
                // A song from elsewhere starts the radio of its Spotify version.
                val seed = if (isSpotifyId(trackId)) trackId
                else spotifySearch("${track.title} ${track.artist}").firstOrNull { it.sameSongAs(track) }?.id
                return@withContext spotifyApi.getRecommendations(seed).map { songs -> songs.toTracks().filter { it.id != trackId } }
            }
            val likedIds = likedSongDao.getLikedSongIds().toSet()

            // 0. Primary: YouTube Related Endpoint (Matching vivi-music's acoustic & style similarity algorithm)
            try {
                val nextResult = com.music.innertube.YouTube.next(com.music.innertube.models.WatchEndpoint(videoId = trackId)).getOrNull()
                val relatedEndpoint = nextResult?.relatedEndpoint
                if (relatedEndpoint != null) {
                    val relatedResult = com.music.innertube.YouTube.related(relatedEndpoint).getOrNull()
                    if (relatedResult != null && relatedResult.songs.isNotEmpty()) {
                        val tracks = relatedResult.songs.map { song ->
                            Track(
                                id = song.id,
                                title = song.title,
                                artist = song.artists.joinToString(", ") { it.name },
                                album = song.album?.name ?: "",
                                albumImageUrl = song.thumbnail,
                                durationMs = (song.duration ?: 0) * 1000L,
                                isLiked = likedIds.contains(song.id),
                                source = "youtube"
                            )
                        }.filterDiverseCharacteristics(maxPerArtist = 2, currentlyPlayingTrackId = trackId)

                        if (tracks.isNotEmpty()) {
                            return@withContext Result.success(tracks)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("MusicRepo", "YouTube related songs failed, falling back", e)
            }

            try {
                val watchEndpoint = com.music.innertube.models.WatchEndpoint(
                    videoId = trackId,
                    playlistId = "RDAMVM$trackId"
                )
                val nextResult = com.music.innertube.YouTube.next(watchEndpoint).getOrNull()
                if (nextResult != null && nextResult.items.isNotEmpty()) {
                    val tracks = nextResult.items.map { it.toTrack() }
                        .filterDiverseCharacteristics(maxPerArtist = 1, currentlyPlayingTrackId = trackId)
                    if (tracks.isNotEmpty()) {
                        return@withContext Result.success(tracks)
                    }
                }
            } catch (e: Exception) {
                Log.e("MusicRepo", "YouTube fallback radio failed", e)
            }

            Result.success(emptyList())
        }
    }

    override fun getTracksByArtist(artistName: String): Flow<List<Track>> = 
        getLikedTracks().map { tracks -> 
            tracks.filter { it.artist.equals(artistName, ignoreCase = true) } 
        }

    override suspend fun toggleLike(trackId: String) {
        val current = likedSongDao.getLikedSong(trackId)
        if (current != null) {
            val newState = !current.isDeleted
            likedSongDao.insertLikedSong(current.copy(isDeleted = newState, isSynced = false, clientTimestamp = System.currentTimeMillis()))
            spotifyRuntime.syncLikeTrack(trackId, liked = !newState)
        } else {
            val history = historyDao.getHistoryForTrack(trackId)
            if (history != null) {
                val entity = LikedSongEntity(
                    id = trackId,
                    title = history.title,
                    artist = history.artist,
                    album = "Unknown",
                    albumImageUrl = history.albumImageUrl,
                    audioUrl = "",
                    durationMs = 0,
                    isSynced = false,
                    isDeleted = false,
                    clientTimestamp = System.currentTimeMillis()
                )
                likedSongDao.insertLikedSong(entity)
                spotifyRuntime.syncLikeTrack(trackId, liked = true)
            }
        }
        try {
            syncScheduler.syncNow()
        } catch (e: Exception) {
            // Ignore
        }
    }

    override suspend fun toggleLikeTrack(track: Track) {
        val allLiked = likedSongDao.getAllLikedSongs().firstOrNull() ?: emptyList()
        val current = allLiked.find { 
            it.id == track.id || 
            (it.title.equals(track.title, ignoreCase = true) && it.artist.equals(track.artist, ignoreCase = true))
        }

        if (current != null) {
            val newState = !current.isDeleted
            likedSongDao.insertLikedSong(current.copy(isDeleted = newState, isSynced = false, clientTimestamp = System.currentTimeMillis()))
            // The liked row can be the same song from another platform.
            listOf(track.id, current.id).firstOrNull(::isSpotifyId)?.let { spotifyRuntime.syncLikeTrack(it, liked = !newState) }
        } else {
            val entity = LikedSongEntity(
                id = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                albumImageUrl = track.albumImageUrl,
                audioUrl = track.audioUrl ?: "",
                durationMs = track.durationMs,
                isSynced = false,
                isDeleted = false,
                clientTimestamp = System.currentTimeMillis()
            )
            likedSongDao.insertLikedSong(entity)
            spotifyRuntime.syncLikeTrack(track.id, liked = true)
        }
        try {
            syncScheduler.syncNow()
        } catch (e: Exception) {
            // Ignore
        }
    }

    override suspend fun recordPlay(track: Track) {
        if (track.title.isBlank() ||
            track.title.startsWith("Track ") ||
            track.title == "Unknown" ||
            track.title == "Loading..."
        ) {
            Log.d("MusicRepo", "Skipping recordPlay for placeholder track: ${track.id} / ${track.title}")
            return
        }

        try {
            historyDao.deletePlaceholderForTrack(track.id)
        } catch (e: Exception) {
            // Ignore
        }

        historyDao.insertHistory(
            HistoryEntity(
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                albumImageUrl = track.albumImageUrl
            )
        )
        // Record play on Supabase too (Part 4: Loop)
        val userId = sessionManager.userId ?: return
        try {
            val devices = deviceDao.getAllDevices().first()
            val deviceId = devices.firstOrNull()?.id ?: "unknown_android"

            postgrest.from("listening_history").insert(
                kotlinx.serialization.json.buildJsonObject {
                    put("user_id", kotlinx.serialization.json.JsonPrimitive(userId))
                    put("song_id", kotlinx.serialization.json.JsonPrimitive(track.id))
                    put("song_title", kotlinx.serialization.json.JsonPrimitive(track.title))
                    put("artist", kotlinx.serialization.json.JsonPrimitive(track.artist))
                    put("album", kotlinx.serialization.json.JsonPrimitive(track.album))
                    put("cover_url", kotlinx.serialization.json.JsonPrimitive(track.albumImageUrl))
                    put("duration_ms", kotlinx.serialization.json.JsonPrimitive(track.durationMs))
                    put("source", kotlinx.serialization.json.JsonPrimitive("stream"))
                    put("client_timestamp", kotlinx.serialization.json.JsonPrimitive(java.time.OffsetDateTime.now().toString()))
                }
            )
        } catch (e: Exception) {
            Log.e("MusicRepo", "Failed to record play on remote", e)
        }
    }

    override suspend fun purgePlaceholderHistory() {
        withContext(Dispatchers.IO) {
            try {
                historyDao.purgePlaceholderHistory()
            } catch (e: Exception) {
                Log.e("MusicRepo", "Failed to purge placeholder history", e)
            }
        }
    }

    override fun getPlaylists(): Flow<List<PlaylistEntity>> = playlistDao.getAllPlaylists()

    override suspend fun getPlaylist(playlistId: String): PlaylistEntity? = playlistDao.getPlaylistById(playlistId)

    override suspend fun createPlaylist(title: String): String {
        val userId = sessionManager.userId ?: return ""
        val playlistId = "playlist_${System.currentTimeMillis()}"
        val entity = PlaylistEntity(
            id = playlistId,
            title = title,
            description = null,
            coverUrl = null,
            isDeleted = false,
            isSynced = false,
            clientTimestamp = System.currentTimeMillis()
        )
        playlistDao.insertPlaylist(entity)
        syncScheduler.syncNow()
        return playlistId
    }


    override suspend fun clearLocalData() {
        coldBootSyncCompleted.set(false)
        historyDao.clearHistory()
        deviceDao.clearAll()
        logDao.clearAll()
        clearSpotifyCache()
        playlistRows.clear()
        prefs.edit().remove("last_replay_synced_user_id").apply()
        ListeningStats.clearAll()
    }

    override suspend fun refreshTracks() {
        // Fetch some trending tracks to populate the home screen
        searchOnline("trending").onSuccess { tracks ->
            tracks.forEach { track ->
                // Don't auto-like them, but maybe we should have a "Trending" table
                // For now, let's just use Search to find them.
            }
        }
    }

    /** Every part on its own, so that a slow or failing one holds up no other. */
    override suspend fun syncFromRemote() = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        val userId = sessionManager.userId ?: return@withContext
        Log.d("SpotifyDebug", "MusicRepo: syncFromRemote started for $userId")

        suspend fun part(name: String, sync: suspend () -> Unit) = try {
            sync()
        } catch (e: Exception) {
            Log.e("SpotifyDebug", "MusicRepo: $name sync FAILED", e)
            Unit
        }

        coroutineScope {
            launch {
                part("Profile") {
                    val profile = postgrest.from("profiles")
                        .select { filter { eq("id", userId) } }
                        .decodeSingleOrNull<Map<String, kotlinx.serialization.json.JsonElement>>()
                    profile?.let {
                        val name = it["account_holder_name"]?.toString()?.removeSurrounding("\"")
                        val avatar = it["avatar_url"]?.toString()?.removeSurrounding("\"")
                        sessionManager.updateProfileMetadata(name, avatar)
                    }
                }
            }
            launch {
                part("Likes") { likedSongDao.insertLikedSongs(playlistRemote.likes(userId).map { it.toLikedSongEntity() }) }
            }
            launch {
                part("Playlists") {
                    val playlists = playlistRemote.playlists(userId)
                    playlistDao.insertPlaylistsFromRemote(playlists.map { it.toPlaylistEntity() })
                    playlistDao.addTracksToPlaylists(playlistRemote.playlistTracks(playlists.map { it.id }).map { it.toCrossRef() })
                }
            }
            launch { part("Recently played") { syncRecentlyPlayed() } }
            launch { part("Replay stats") { syncReplayStats() } }
        }
        Log.i("SpotifyDebug", "MusicRepo: Full sync completed (with potential partial failures logged)")
    }

    override suspend fun syncReplayStats() {
        val userId = sessionManager.userId ?: return
        withContext(Dispatchers.IO) {
            try {
                val remoteStats = postgrest.from("user_replay_stats")
                    .select { filter { eq("user_id", userId) } }
                    .decodeList<UserReplayStatDto>()

                val lastSyncedUser = prefs.getString("last_replay_synced_user_id", null)
                if (remoteStats.isEmpty()) {
                    // Fresh account or cleared remote stats: purge stale/test local cache
                    ListeningStats.clearAll()
                } else {
                    if (lastSyncedUser != null && lastSyncedUser != userId) {
                        ListeningStats.clearAll()
                    }
                    // Stale-while-revalidate: seamlessly replace local cache with authoritative Supabase state
                    ListeningStats.replaceWithRemoteRows(remoteStats)
                }
                prefs.edit().putString("last_replay_synced_user_id", userId).apply()
            } catch (e: Exception) {
                Log.w("MusicRepo", "Failed syncing user_replay_stats from Supabase", e)
            }
        }
    }

    override suspend fun performColdBootSync(force: Boolean) {
        if (!force && coldBootSyncCompleted.get()) return
        coldBootSyncMutex.withLock {
            if (!force && coldBootSyncCompleted.get()) return@withLock
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val remoteJob = async { runCatching { syncFromRemote() } }
                    val spotifyJob = async { runCatching { backgroundSyncSpotifyPlaylists() } }
                    remoteJob.await()
                    // After Supabase's rows, so that a like only waiting to be sent is known here.
                    runCatching { importSpotifyLikes() }.onFailure { Log.w("MusicRepo", "Liked Songs import failed", it) }
                    spotifyJob.await()
                    runCatching { fillEmptySpotifyPlaylists() }.onFailure { Log.w("MusicRepo", "Playlist songs not fetched", it) }
                }
            }
            coldBootSyncCompleted.set(true)
        }
    }

    /**
     * Songs liked in Spotify become liked here. The first time for an account the whole list is read,
     * later only down to the first page without news.
     * shortcut: a song un-liked in Spotify's own app stays liked here, compare the whole list when that matters.
     */
    private suspend fun importSpotifyLikes() {
        if (!spotifyConnected) return
        val doneKey = "spotify_likes_imported_${sessionManager.activeSpotifyAccountId.orEmpty()}"
        val waiting = spotifyRuntime.pendingLikeChanges()
        val now = System.currentTimeMillis()
        var offset = 0
        while (true) {
            val songs = spotifyApi.getLikedSongs(offset).getOrThrow().toTracks()
            // toTracks() has marked the ones that are liked here already.
            val missing = songs.filter { it.id !in waiting && !it.isLiked }
            likedSongDao.insertLikedSongs(missing.mapIndexed { index, track ->
                // Spotify lists the newest first; keep that order here.
                val likedAt = now - offset - index
                track.toLikedEntity().copy(createdAt = likedAt, clientTimestamp = likedAt)
            })
            offset += 50
            if (songs.isEmpty() || (missing.isEmpty() && prefs.getBoolean(doneKey, false))) break
        }
        prefs.edit().putBoolean(doneKey, true).apply()
        syncScheduler.syncNow()
    }

    override suspend fun syncRecentlyPlayed() {
        val userId = sessionManager.userId ?: return
        try {
            // Optimized: Fetch rich metadata directly from Supabase (matching Web App logic)
            val history = postgrest.from("listening_history")
                .select {
                    filter { eq("user_id", userId) }
                    order("played_at", io.github.jan.supabase.postgrest.query.Order.DESCENDING)
                    limit(50)
                }
                .decodeList<ListeningHistoryDto>()
            
            if (history.isEmpty()) {
                Log.d("MusicRepo", "No remote history found for user $userId")
                return
            }

            // Map DTOs directly to Room entities — NO extra Spotify call needed!
            val entities = history.map { dto ->
                HistoryEntity(
                    trackId = dto.song_id,
                    title = dto.song_title,
                    artist = dto.artist ?: "Unknown",
                    album = dto.album ?: "",
                    albumImageUrl = dto.cover_url ?: ""
                )
            }
            
            historyDao.insertHistory(entities)
            Log.d("MusicRepo", "Synced ${entities.size} history items directly from Supabase")
            
        } catch (e: Exception) {
            Log.e("MusicRepo", "Sync recently played failed", e)
        }
    }

    override suspend fun seedMockData() {
        Log.d("MusicRepo", "Seeding mock data...")
        // Seed with some popular tracks if the DB is empty
        val popularQueries = listOf("The Weeknd", "Justin Bieber", "Dua Lipa", "Drake")
        popularQueries.forEach { query ->
            searchOnline(query).onSuccess { tracks ->
                tracks.take(3).forEach { track ->
                    likedSongDao.insertLikedSong(
                        LikedSongEntity(
                            id = track.id,
                            title = track.title,
                            artist = track.artist,
                            album = track.album,
                            albumImageUrl = track.albumImageUrl,
                            audioUrl = track.audioUrl ?: "",
                            durationMs = track.durationMs,
                            isSynced = false,
                            isDeleted = false,
                            clientTimestamp = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
        syncScheduler.syncNow()
    }


    override fun getPlaylistTracks(playlistId: String): Flow<List<Track>> = 
        playlistDao.getTracksForPlaylist(playlistId).map { refs -> 
            refs.filter { !it.isDeleted }.map { it.toDomain() } 
        }

    override suspend fun renamePlaylist(playlistId: String, newTitle: String) {
        val playlist = playlistDao.getPlaylistById(playlistId) ?: return
        playlistDao.updatePlaylist(playlist.copy(title = newTitle, isSynced = false, clientTimestamp = System.currentTimeMillis()))
        syncScheduler.syncNow()
    }

    override suspend fun updatePlaylistCover(playlistId: String, coverUrl: String) {
        // 1. Update in local Room database if present
        val localPlaylist = playlistDao.getPlaylistById(playlistId)
        if (localPlaylist != null) {
            playlistDao.updatePlaylist(localPlaylist.copy(coverUrl = coverUrl, isSynced = false, clientTimestamp = System.currentTimeMillis()))
            syncScheduler.syncNow()
        }

        // 2. Update the cached Spotify playlist
        cachedPlaylistDao.updateCover(playlistId, coverUrl)

        // 3. Update in Supabase `spotify_playlists` table if user logged in
        // Only send web-compatible URLs (http://, https://, data:image/...) to Supabase
        if (coverUrl.startsWith("http://") || coverUrl.startsWith("https://") || coverUrl.startsWith("data:image/")) {
            val userId = sessionManager.userId
            if (userId != null) {
                try {
                    postgrest.from("spotify_playlists")
                        .update(mapOf("image" to coverUrl)) {
                            filter {
                                eq("user_id", userId)
                                eq("playlist_id", playlistId)
                            }
                        }
                } catch (e: Exception) {
                    Log.e("MusicRepo", "Failed updating playlist cover in Supabase", e)
                }
            }
        }
    }

    override suspend fun deletePlaylist(playlistId: String) {
        addDeletedSpotifyPlaylistId(playlistId)
        
        // 1. Remove from the cached Spotify playlists
        cachedPlaylistDao.deletePlaylist(playlistId)

        // 2. Delete from Supabase if user logged in
        val userId = sessionManager.userId
        if (userId != null) {
            try {
                playlistRemote.deleteSpotifyPlaylists(userId, listOf(playlistId))
            } catch (e: Exception) {
                Log.e("MusicRepo", "Failed to delete Spotify playlist from Supabase", e)
            }
        }

        // 3. Mark as deleted in local Room database if present
        val playlist = playlistDao.getPlaylistById(playlistId)
        if (playlist != null) {
            playlistDao.updatePlaylist(playlist.copy(isDeleted = true, isSynced = false, clientTimestamp = System.currentTimeMillis()))
            syncScheduler.syncNow()
        }
    }

    /** The song's data from wherever it is known: Spotify, a liked or played row, or YouTube. */
    private suspend fun trackMetadata(trackId: String): Track? {
        if (isSpotifyId(trackId) && spotifyConnected) {
            spotifyApi.getTrack(trackId).getOrNull()?.let { return listOf(it).toTracks().firstOrNull() }
        }
        likedSongDao.getLikedSong(trackId)?.let { return it.toDomain() }
        historyDao.getHistoryForTrack(trackId)?.let {
            return Track(id = trackId, title = it.title, artist = it.artist, album = it.album, albumImageUrl = it.albumImageUrl, durationMs = 0L)
        }
        cachedPlaylistDao.findTrack(trackId)?.let { return it.toDomainTrack() }
        return if (isSpotifyId(trackId)) null else resolveTrackLinks(trackId).getOrNull()?.takeIf { it.id == trackId }
    }

    override suspend fun addTrackToPlaylist(playlistId: String, trackId: String) {
        addTracksToPlaylist(playlistId, listOf(trackMetadata(trackId) ?: return))
    }

    override suspend fun addTracksToPlaylist(playlistId: String, tracks: List<Track>) {
        if (isSpotifyId(playlistId)) {
            tracks.forEach { addToSpotifyPlaylist(playlistId, it) }
            return
        }
        val now = System.currentTimeMillis()
        playlistDao.addTracksToPlaylists(tracks.map { track ->
            PlaylistTrackCrossRef(
                playlistId = playlistId,
                trackId = track.id,
                title = track.title,
                artist = track.artist,
                album = track.album,
                albumImageUrl = track.albumImageUrl,
                durationMs = track.durationMs,
                isSynced = false,
                isDeleted = false,
                clientTimestamp = now
            )
        })
        syncScheduler.syncNow()
    }

    override suspend fun isTrackInPlaylist(playlistId: String, trackId: String): Boolean {
        if (isSpotifyId(playlistId)) return cachedTracks(playlistId).any { it.id == trackId }
        val crossRef = playlistDao.getCrossRef(playlistId, trackId)
        return crossRef != null && !crossRef.isDeleted
    }

    override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        if (isSpotifyId(playlistId)) {
            if (!spotifyConnected) return
            playlistWrites.withLock {
                saveSpotifyTracks(playlistId, cachedTracks(playlistId).filter { it.id != trackId })
                queuePlaylistChange(SpotifyWrite.Kind.REMOVE, playlistId, trackId)
            }
            return
        }
        val ref = playlistDao.getCrossRef(playlistId, trackId) ?: return
        playlistDao.addTrackToPlaylist(ref.copy(isDeleted = true, isSynced = false, clientTimestamp = System.currentTimeMillis()))
        syncScheduler.syncNow()
    }

    override suspend fun addToSpotifyPlaylist(playlistId: String, track: Track): PlaylistAddResult = withContext(Dispatchers.IO) {
        if (!spotifyConnected) return@withContext PlaylistAddResult.FAILED
        val song = if (isSpotifyId(track.id)) track else {
            val found = spotifyApi.searchTracks("${track.title} ${track.artist}").getOrElse { return@withContext PlaylistAddResult.FAILED }
            found.tracks?.items.orEmpty().toTracks().recordingOf(track) ?: track
        }
        if (!isSpotifyId(song.id) && (song.source == "local" || song.localPath != null)) return@withContext PlaylistAddResult.NOT_ON_SPOTIFY
        // A playlist nobody opened yet has no songs here to look for duplicates in.
        if (cachedTracks(playlistId).isEmpty()) refreshSpotifyTracks(playlistId)
        playlistWrites.withLock {
            val here = cachedTracks(playlistId)
            if (here.any { it.id == song.id || it.id == track.id || (song.id != track.id && it.sameSongAs(song)) }) {
                return@withContext PlaylistAddResult.ALREADY_THERE
            }
            saveSpotifyTracks(playlistId, here + song)
            queuePlaylistChange(SpotifyWrite.Kind.ADD, playlistId, song.id)
        }
        when {
            !isSpotifyId(song.id) -> PlaylistAddResult.ONLY_IN_VIBEVAULT
            song.id != track.id -> PlaylistAddResult.ADDED_SPOTIFY_VERSION
            else -> PlaylistAddResult.ADDED
        }
    }

    override suspend fun getCanvasUrl(track: Track): String? = withContext(Dispatchers.IO) {
        if (!spotifyConnected) return@withContext null
        val id = if (isSpotifyId(track.id)) track.id else spotifySearch("${track.title} ${track.artist}").recordingOf(track)?.id
        id?.let { spotifyApi.getCanvas(it).getOrNull() }?.ifEmpty { null }
    }

    override fun getSpotifyRecentlyPlayed(): Flow<List<Track>> =
        bySource({ spotifyApi.getRecentlyPlayed().getOrNull().orEmpty().toTracks() }, flowOf(emptyList()))

    @Volatile
    private var cachedFeaturedPlaylists: List<Playlist>? = null
    @Volatile
    private var cachedFeaturedTimestamp: Long = 0L

    override fun getFeaturedPlaylists(): Flow<List<Playlist>> = bySource(
        spotify = {
            spotifyApi.getFeaturedPlaylists().getOrNull().orEmpty().map { dto ->
                Playlist(
                    id = dto.id,
                    title = dto.name,
                    description = dto.description,
                    coverUrl = dto.images.firstOrNull()?.url,
                    ownerName = dto.owner?.displayName
                )
            }
        },
        other = youTubeFeaturedPlaylists()
    )

    private fun youTubeFeaturedPlaylists(): Flow<List<Playlist>> = flow {
        val now = System.currentTimeMillis()
        val cacheTtlMs = 60 * 60 * 1000L // 1 hour TTL
        
        cachedFeaturedPlaylists?.let { cached ->
            if (now - cachedFeaturedTimestamp < cacheTtlMs && cached.isNotEmpty()) {
                emit(cached)
                return@flow
            }
        }

        val dynamicPlaylists = mutableListOf<Playlist>()

        try {
            val homePage = com.music.innertube.YouTube.home().getOrNull()
            
            homePage?.sections?.forEach { section ->
                section.items.filterIsInstance<com.music.innertube.models.PlaylistItem>().forEach { item ->
                    if (item.id.isNotBlank() && item.title.isNotBlank() && dynamicPlaylists.none { it.id == item.id }) {
                        dynamicPlaylists.add(
                            Playlist(
                                id = item.id,
                                title = item.title,
                                description = section.title,
                                coverUrl = item.thumbnail,
                                ownerName = item.author?.name ?: "YouTube Music",
                                trackCount = 50
                            )
                        )
                    }
                }
            }

            if (dynamicPlaylists.isEmpty()) {
                val explorePage = com.music.innertube.YouTube.explore().getOrNull()
                explorePage?.newReleaseAlbums?.forEach { album ->
                    if (album.playlistId != null && album.title.isNotBlank() && dynamicPlaylists.none { it.id == album.playlistId }) {
                        dynamicPlaylists.add(
                            Playlist(
                                id = album.playlistId!!,
                                title = album.title,
                                description = album.artists?.firstOrNull()?.name ?: "New Release",
                                coverUrl = album.thumbnail,
                                ownerName = album.artists?.firstOrNull()?.name ?: "YouTube Music",
                                trackCount = 50
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("MusicRepository", "Failed to fetch dynamic InnerTube browse playlists", e)
        }

        if (dynamicPlaylists.isNotEmpty()) {
            cachedFeaturedPlaylists = dynamicPlaylists
            cachedFeaturedTimestamp = now
            emit(dynamicPlaylists)
        } else {
            val fallback = listOf(
                Playlist(
                    id = "RDCLAK5uy_kL21mX1f0b001n-071a9l9019",
                    title = "Global Top 50",
                    description = "The most played tracks right now across the globe.",
                    coverUrl = "https://lh3.googleusercontent.com/w4pS8M-a26",
                    ownerName = "YouTube Music",
                    trackCount = 50
                ),
                Playlist(
                    id = "RDCLAK5uy_n9FAC29uL9d4",
                    title = "Today's Hits",
                    description = "Biggest hit songs right now.",
                    coverUrl = "https://lh3.googleusercontent.com/v_18pL0m02",
                    ownerName = "VibeVault",
                    trackCount = 50
                ),
                Playlist(
                    id = "RDCLAK5uy_m-78_g3xX0",
                    title = "Pop Rising",
                    description = "The next generation of pop superstars.",
                    coverUrl = "https://lh3.googleusercontent.com/a-10xP0",
                    ownerName = "VibeVault",
                    trackCount = 50
                ),
                Playlist(
                    id = "RDCLAK5uy_l4309uX_0",
                    title = "Chill Vibes",
                    description = "Relaxing, acoustic and chill hits.",
                    coverUrl = "https://lh3.googleusercontent.com/b-20yQ1",
                    ownerName = "VibeVault",
                    trackCount = 50
                )
            )
            cachedFeaturedPlaylists = fallback
            cachedFeaturedTimestamp = now
            emit(fallback)
        }
    }

    /** The first song of each of the newest albums by followed artists. */
    override fun getNewReleases(): Flow<List<Track>> = bySource(
        spotify = {
            val albums = spotifyApi.getNewReleases().getOrNull().orEmpty().distinctBy { it.id }.take(12)
            coroutineScope {
                albums.map { album -> async { spotifyApi.getAlbumTracks(album.id).getOrNull()?.firstOrNull() } }.awaitAll()
            }.filterNotNull().toTracks()
        },
        other = flowOf(emptyList())
    )

    override fun getTopArtists(): Flow<List<Artist>> = bySource(
        spotify = {
            spotifyApi.getTopArtists().getOrNull().orEmpty().map { artist ->
                // By name: that is how the artist screen is opened everywhere.
                Artist(id = artist.name, name = artist.name, imageUrl = artist.images.firstOrNull()?.url)
            }
        },
        other = flowOf(emptyList())
    )

    private val gson = com.google.gson.Gson()
    private val prefs get() = sessionManager.prefs

    private suspend fun clearSpotifyCache() {
        prefs.edit().remove("deleted_spotify_playlist_ids").apply()
        cachedPlaylistDao.clearAllSpotifyCache()
    }

    /** One library sync at a time; the cold boot and a fresh sign-in ask for one together. */
    private val librarySync = Mutex()

    /** Guards reading a playlist's songs and writing them back. */
    private val playlistWrites = Mutex()

    /** Songs put into or taken out of a Spotify playlist that its copy in Supabase still has to be told about. */
    private val playlistRows = SpotifySyncQueue(File(context.filesDir, "spotify/pending-playlist-rows.json"), ::sendPlaylistRow)

    private suspend fun sendPlaylistRow(write: SpotifyWrite) {
        val userId = sessionManager.userId
        val playlistId = write.playlistId
        if (userId == null || userId != write.accountId || playlistId == null) return
        if (write.kind == SpotifyWrite.Kind.REMOVE) {
            playlistRemote.deleteSpotifyTracks(userId, playlistId, listOf(write.trackId))
        } else {
            val tracks = cachedTracks(playlistId)
            val position = tracks.indexOfFirst { it.id == write.trackId }
            if (position >= 0) playlistRemote.saveSpotifyTracks(listOf(tracks[position].toSpotifyRow(userId, playlistId, position)))
        }
    }

    private fun queuePlaylistChange(kind: SpotifyWrite.Kind, playlistId: String, trackId: String) {
        if (kind == SpotifyWrite.Kind.ADD) spotifyRuntime.syncAddTrackToPlaylist(playlistId, trackId)
        else spotifyRuntime.syncRemoveTrackFromPlaylist(playlistId, trackId)
        sessionManager.userId?.let { playlistRows.add(SpotifyWrite(kind, trackId, playlistId, accountId = it)) }
        repoScope.launch { if (!playlistRows.drain()) syncScheduler.syncNow() }
    }

    override suspend fun flushPlaylistChanges(): Boolean = playlistRows.drain()

    private fun getDeletedSpotifyPlaylistIds(): Set<String> {
        return prefs.getStringSet("deleted_spotify_playlist_ids", emptySet()) ?: emptySet()
    }

    private fun addDeletedSpotifyPlaylistId(id: String) {
        val current = getDeletedSpotifyPlaylistIds().toMutableSet()
        current.add(id)
        prefs.edit().putStringSet("deleted_spotify_playlist_ids", current).apply()
    }

    /** The library used to be JSON in the encrypted preferences; the first start with it in Room moves it over. */
    private suspend fun importOldLibrary() {
        val json = prefs.getString("persistent_spotify_playlists", null) ?: return
        val deletedIds = getDeletedSpotifyPlaylistIds()
        val old: List<Playlist> = runCatching {
            gson.fromJson<List<Playlist>>(json, object : com.google.gson.reflect.TypeToken<List<Playlist>>() {}.type)
        }.getOrNull().orEmpty().filter { it.id !in deletedIds }
        cachedPlaylistDao.importLibrary(old.toLibrary())
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("persistent_spotify_") }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun List<Playlist>.toLibrary(): List<CachedPlaylistEntity> = mapIndexed { index, playlist ->
        CachedPlaylistEntity(
            playlistId = playlist.id,
            title = playlist.title,
            ownerName = playlist.ownerName.orEmpty(),
            coverUrl = playlist.coverUrl?.takeIf { it.isNotBlank() },
            trackCount = playlist.trackCount,
            source = "spotify",
            description = playlist.description,
            ownerId = playlist.ownerId?.takeIf { it.isNotBlank() },
            libraryOrder = index
        )
    }

    override fun getUserSpotifyPlaylists(): Flow<List<Playlist>> = cachedPlaylistDao.observeLibrary()
        .onStart { importOldLibrary() }
        .map { rows ->
            rows.map {
                Playlist(
                    id = it.playlistId,
                    title = it.title,
                    description = it.description,
                    coverUrl = it.coverUrl,
                    ownerName = it.ownerName.ifBlank { null },
                    ownerId = it.ownerId,
                    trackCount = it.trackCount
                )
            }
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    private suspend fun cachedTracks(playlistId: String): List<Track> = cachedPlaylistDao.getPlaylistTracks(playlistId).map { it.toDomainTrack() }

    private fun Track.toCachedTrack(playlistId: String, position: Int, source: String) = CachedPlaylistTrackEntity(
        playlistId = playlistId,
        sortOrder = position,
        trackId = id,
        title = title,
        artist = artist,
        album = album,
        albumImageUrl = albumImageUrl,
        audioUrl = audioUrl,
        durationMs = durationMs,
        source = source
    )

    /** Call it with [playlistWrites] held. */
    private suspend fun saveSpotifyTracks(playlistId: String, tracks: List<Track>) {
        if (cachedPlaylistDao.getPlaylistMeta(playlistId) == null) {
            cachedPlaylistDao.upsertPlaylistMeta(
                CachedPlaylistEntity(playlistId = playlistId, title = "Playlist", ownerName = "Spotify", source = "spotify")
            )
        }
        val changed = cachedPlaylistDao.replacePlaylistTracksIfChanged(
            playlistId,
            tracks.mapIndexed { index, track -> track.toCachedTrack(playlistId, index, if (isSpotifyId(track.id)) "spotify" else track.source) }
        )
        if (changed) cachedPlaylistDao.updateTrackCounts()
    }

    private fun Track.toSpotifyRow(userId: String, playlistId: String, position: Int) = SupabaseSpotifyPlaylistTrackDto(
        userId = userId,
        playlistId = playlistId,
        spotifyTrackId = id,
        title = title,
        artist = artist,
        album = album,
        coverUrl = albumImageUrl,
        durationMs = durationMs,
        position = position
    )

    private fun SupabaseSpotifyPlaylistTrackDto.toTrack() = Track(
        id = spotifyTrackId,
        title = title,
        artist = artist,
        album = album,
        albumImageUrl = coverUrl,
        durationMs = durationMs
    )

    private suspend fun fetchSpotifyTracks(playlistId: String): List<Track>? {
        if (!spotifyConnected) return null
        return spotifyApi.getPlaylistTracks(playlistId).getOrNull()?.mapNotNull { item ->
            val t = item.track ?: item.item ?: return@mapNotNull null
            Track(
                id = t.id ?: return@mapNotNull null,
                title = t.name,
                artist = t.artists.firstOrNull()?.name ?: "Unknown",
                album = t.album?.name ?: "Unknown",
                albumImageUrl = t.album?.images?.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }?.url.orEmpty(),
                durationMs = t.durationMs
            )
        }?.distinctBy { it.id }
    }

    private suspend fun fetchSpotifyRows(playlistId: String): List<SupabaseSpotifyPlaylistTrackDto>? = try {
        sessionManager.userId?.let { playlistRemote.spotifyTracks(it, listOf(playlistId)).sortedBy { row -> row.position } }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MusicRepo", "Supabase has no answer for playlist $playlistId", e)
        null
    }

    /**
     * Asks Spotify and Supabase once each, at the same time, and brings Room and then Supabase up to date.
     * False when neither answered.
     */
    private suspend fun refreshSpotifyTracks(playlistId: String): Boolean = coroutineScope {
        suspend fun changes() = (spotifyRuntime.pendingPlaylistChanges() + playlistRows.pending()).filter { it.playlistId == playlistId }

        val waitingBefore = changes()
        var before = cachedTracks(playlistId).map { it.id }.toSet()
        val copy = async { fetchSpotifyRows(playlistId) }
        val live = async { fetchSpotifyTracks(playlistId) }

        val rows = copy.await()
        if (before.isEmpty() && !rows.isNullOrEmpty()) {
            // Supabase is usually first: its songs are on screen while Spotify still answers.
            playlistWrites.withLock {
                if (cachedTracks(playlistId).isEmpty()) {
                    saveSpotifyTracks(playlistId, rows.map { it.toTrack() })
                    before = rows.map { it.spotifyTrackId }.toSet()
                }
            }
        }
        val spotify = live.await()
        if (rows == null && spotify == null) return@coroutineScope false

        val merged = playlistWrites.withLock {
            val here = cachedTracks(playlistId)
            val ids = here.map { it.id }.toSet()
            val waiting = waitingBefore + changes()
            // Compared with [before], what was added or removed here while the answers were on their way.
            val merged = mergeSpotifyPlaylist(
                // An empty answer for a playlist that has songs here is a failed one.
                spotify = spotify?.takeIf { it.isNotEmpty() || here.isEmpty() },
                copy = rows?.map { it.toTrack() }?.takeIf { it.isNotEmpty() || here.isEmpty() },
                here = here,
                added = waiting.filter { it.kind == SpotifyWrite.Kind.ADD }.map { it.trackId }.toSet().intersect(ids) + (ids - before),
                removed = waiting.filter { it.kind == SpotifyWrite.Kind.REMOVE }.map { it.trackId }.toSet() - ids + (before - ids)
            )
            saveSpotifyTracks(playlistId, merged)
            merged
        }

        val userId = sessionManager.userId
        if (userId != null && rows != null && !spotify.isNullOrEmpty()) {
            try {
                val stored = rows.associate { it.spotifyTrackId to it.copy(createdAt = null) }
                val wanted = merged.mapIndexed { index, track -> track.toSpotifyRow(userId, playlistId, index) }
                val wantedIds = merged.map { it.id }.toSet()
                playlistRemote.deleteSpotifyTracks(userId, playlistId, stored.keys.filter { isSpotifyId(it) && it !in wantedIds })
                playlistRemote.saveSpotifyTracks(wanted.filter { stored[it.spotifyTrackId] != it })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("SpotifySync", "Error storing tracks for $playlistId", e)
            }
        }
        true
    }

    /** Songs for the library's playlists that have none here yet, all in one go. */
    private suspend fun fillEmptySpotifyPlaylists() {
        val userId = sessionManager.userId ?: return
        val filled = cachedPlaylistDao.getPlaylistIdsWithTracks().toSet()
        val empty = cachedPlaylistDao.getLibrary().map { it.playlistId }.filter { it !in filled }
        if (empty.isEmpty()) return
        val rows = playlistRemote.spotifyTracks(userId, empty).groupBy { it.playlistId }.flatMap { (playlistId, songs) ->
            songs.sortedBy { it.position }.mapIndexed { index, row ->
                row.toTrack().toCachedTrack(playlistId, index, if (isSpotifyId(row.spotifyTrackId)) "spotify" else "stream")
            }
        }
        playlistWrites.withLock { cachedPlaylistDao.fillEmptyPlaylists(rows) }
    }

    private suspend fun savePlaylistCacheToRoom(
        playlistId: String,
        meta: CachedPlaylistEntity,
        tracks: List<Track>,
        source: String
    ) {
        // An empty remote answer is usually a failed fetch, so it must not wipe tracks that are already cached
        val keptTracks = if (tracks.isEmpty()) cachedPlaylistDao.getPlaylistTracks(playlistId) else emptyList()
        cachedPlaylistDao.upsertPlaylistMetaIfChanged(
            if (keptTracks.isEmpty()) meta else meta.copy(trackCount = keptTracks.size)
        )
        if (keptTracks.isNotEmpty()) return
        val entities = tracks.mapIndexed { idx, track -> track.toCachedTrack(playlistId, idx, source) }
        cachedPlaylistDao.replacePlaylistTracksIfChanged(playlistId, entities)
    }

    private fun CachedPlaylistTrackEntity.toDomainTrack(): Track = Track(
        id = trackId,
        title = title,
        artist = artist,
        album = album,
        albumImageUrl = albumImageUrl,
        audioUrl = audioUrl,
        durationMs = durationMs,
        source = source
    )

    override fun observeCachedPlaylistTracks(playlistId: String): Flow<List<Track>> =
        cachedPlaylistDao.observePlaylistTracks(playlistId)
            .map { list -> list.map { it.toDomainTrack() } }
            .distinctUntilChanged()

    override fun observeCachedPlaylistMeta(playlistId: String): Flow<PlaylistEntity?> =
        cachedPlaylistDao.observePlaylistMeta(playlistId)
            .map { meta ->
                meta?.let {
                    PlaylistEntity(
                        id = it.playlistId,
                        title = it.title,
                        ownerName = it.ownerName.ifBlank { null },
                        coverUrl = it.coverUrl,
                        trackCount = it.trackCount,
                        createdAt = 0L,
                        updatedAt = it.updatedAt
                    )
                }
            }
            .distinctUntilChanged()

    override suspend fun syncRemotePlaylistInBackground(playlistId: String): Boolean = withContext(Dispatchers.IO) {
        try {
            if (playlistId.startsWith("album:")) {
                val data = playlistId.removePrefix("album:").split("::")
                val albumName = data.getOrNull(0).orEmpty()
                val artistName = data.getOrNull(1).orEmpty()
                if (albumName.isBlank()) return@withContext false

                val query = if (artistName.isNotEmpty()) "$albumName $artistName" else albumName
                var filtered = catalogueSearch(query).getOrNull().orEmpty().filter {
                    (it.album.contains(albumName, ignoreCase = true) || albumName.contains(it.album, ignoreCase = true)) &&
                        (artistName.isEmpty() || it.artist.contains(artistName, ignoreCase = true) || artistName.contains(it.artist, ignoreCase = true))
                }.distinctBy { it.title.trim().lowercase() }

                if (filtered.isEmpty() && artistName.isNotEmpty()) {
                    filtered = catalogueSearch(albumName).getOrNull().orEmpty().filter {
                        it.album.contains(albumName, ignoreCase = true) || albumName.contains(it.album, ignoreCase = true)
                    }.distinctBy { it.title.trim().lowercase() }
                }

                if (filtered.isNotEmpty()) {
                    val meta = CachedPlaylistEntity(
                        playlistId = playlistId,
                        title = albumName,
                        ownerName = artistName.ifBlank { "Album" },
                        coverUrl = filtered.firstOrNull()?.albumImageUrl?.takeIf { it.isNotBlank() },
                        trackCount = filtered.size,
                        source = "album"
                    )
                    savePlaylistCacheToRoom(playlistId, meta, filtered, source = "album")
                }
                return@withContext filtered.isNotEmpty()
            }

            // Local Supabase-backed user playlist: refresh remote delta into Room if signed in
            if (playlistDao.getPlaylistById(playlistId) != null) {
                if (sessionManager.userId == null) return@withContext false
                val known = playlistDao.getTracksForPlaylist(playlistId).first().toSet()
                playlistDao.addTracksToPlaylists(playlistRemote.playlistTracks(listOf(playlistId)).map { it.toCrossRef() }.filter { it !in known })
                return@withContext true
            }

            if (isSpotifyId(playlistId)) return@withContext refreshSpotifyTracks(playlistId)

            // Try YouTube playlist
            com.music.innertube.YouTube.playlist(playlistId).onSuccess { page ->
                val convertedTracks = page.songs.map { song ->
                    Track(
                        id = song.id,
                        title = song.title,
                        artist = song.artists.joinToString(", ") { it.name }
                            .ifBlank { page.playlist.author?.name ?: "Unknown" },
                        album = song.album?.name ?: "",
                        albumImageUrl = song.thumbnail.ifBlank { page.playlist.thumbnail ?: "" },
                        durationMs = (song.duration ?: 0) * 1000L
                    )
                }
                val meta = CachedPlaylistEntity(
                    playlistId = playlistId,
                    title = page.playlist.title,
                    ownerName = page.playlist.author?.name ?: "YouTube Music",
                    coverUrl = page.playlist.thumbnail,
                    trackCount = convertedTracks.size,
                    source = "youtube"
                )
                savePlaylistCacheToRoom(playlistId, meta, convertedTracks, source = "youtube")
            }.isSuccess
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("MusicRepo", "Background playlist sync failed for $playlistId", e)
            false
        }
    }

    override suspend fun getSpotifyPlaylistTracks(playlistId: String): List<Track> = withContext(Dispatchers.IO) {
        cachedTracks(playlistId).ifEmpty {
            syncRemotePlaylistInBackground(playlistId)
            cachedTracks(playlistId)
        }
    }

    override fun getBrowseCategories(): Flow<List<Category>> = bySource(
        spotify = { spotifyApi.getBrowseCategories().getOrNull().orEmpty().map { Category(it.id, it.name, it.imageUrl) } },
        other = flowOf(emptyList())
    )

    companion object {
        @Volatile
        var activeSearchInstance = "https://us-west.monochrome.tf"

        /** Spotify's own "Top 50 - Global" playlist. */
        private const val GLOBAL_TOP_50 = "37i9dQZEVXbMDoHDwVN2tF"
    }

    override suspend fun searchSpotifyAll(query: String): Result<SpotifySearchResult> {
        if (spotifyConnected) {
            val artists = spotifyApi.searchArtists(query).getOrNull().orEmpty()
            return Result.success(
                SpotifySearchResult(
                    tracks = spotifySearch(query),
                    artists = artists.map { Artist(id = it.name, name = it.name, imageUrl = it.images.firstOrNull()?.url) }
                )
            )
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            try {
                var searchQuery = query
                val baseInstances = listOf(
                    "https://us-west.monochrome.tf",
                    "https://eu-central.monochrome.tf",
                    "https://api.monochrome.tf",
                    "https://monochrome-api.samidy.com",
                    "https://hifi-two.spotisaver.net"
                )
                
                val active = activeSearchInstance
                val API_INSTANCES = listOf(active) + baseInstances.filter { it != active }

                for (instance in API_INSTANCES) {
                    try {
                        val url = java.net.URL("$instance/search/?limit=25&s=${java.net.URLEncoder.encode(searchQuery, "UTF-8")}")
                        val connection = url.openConnection() as java.net.HttpURLConnection
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 5000
                        connection.readTimeout = 5000

                        if (connection.responseCode == 200) {
                            val response = connection.inputStream.bufferedReader().readText()
                            val json = org.json.JSONObject(response)
                            val data = json.optJSONObject("data")
                            val items = data?.optJSONArray("items") ?: org.json.JSONArray()
                            
                            val tracks = mutableListOf<Track>()
                            val likedIds = likedSongDao.getLikedSongIds().toSet()
                            
                            for (i in 0 until items.length()) {
                                val content = items.getJSONObject(i)
                                
                                val trackId = content.optInt("id", 0).toString()
                                if (trackId == "0") continue
                                
                                val title = content.optString("title", "Unknown")
                                val durationSec = content.optInt("duration", 0)
                                
                                val artistObj = content.optJSONObject("artist")
                                val artistName = artistObj?.optString("name", "Unknown") ?: "Unknown"
                                
                                val albumObj = content.optJSONObject("album")
                                val albumName = albumObj?.optString("title", "Unknown") ?: "Unknown"
                                
                                val coverUuid = albumObj?.optString("cover", "") ?: ""
                                val coverUrl = if (coverUuid.isNotEmpty()) {
                                    "https://resources.tidal.com/images/${coverUuid.replace("-", "/")}/640x640.jpg"
                                } else ""
                                
                                tracks.add(Track(
                                    id = trackId,
                                    title = title,
                                    artist = artistName,
                                    album = albumName,
                                    albumImageUrl = coverUrl,
                                    durationMs = durationSec * 1000L,
                                    isLiked = likedIds.contains(trackId),
                                    source = "tidal"
                                ))
                            }
                            activeSearchInstance = instance
                            return@withContext Result.success(SpotifySearchResult(tracks, emptyList(), emptyList(), emptyList()))
                        }
                    } catch (e: Exception) {
                        Log.w("MusicRepo", "Search failed via $instance", e)
                    }
                }
                Result.failure(Exception("All API instances failed for search"))
            } catch (e: Exception) {
                Log.e("MusicRepo", "Search failed with exception", e)
                Result.failure(e)
            }
        }
    }

    override fun getGlobalTop50(): Flow<List<Track>> = flow {
        if (spotifyConnected) {
            val chart = spotifyApi.getPlaylistTracks(GLOBAL_TOP_50).getOrNull().orEmpty().mapNotNull { it.track }.toTracks()
            emit(chart.ifEmpty { spotifySearch("top hits") })
            return@flow
        }
        searchSpotifyAll("billboard hot 100").onSuccess { result ->
            emit(result.tracks)
        }.onFailure { 
            emit(emptyList())
        }
    }

    /** The user's own picture for a playlist; Spotify's may have changed there. */
    private fun String.isOwnCover() = isNotBlank() && "scdn.co" !in this && "spotifycdn" !in this

    override suspend fun backgroundSyncSpotifyPlaylists(): Unit = librarySync.withLock {
        importOldLibrary()
        val userId = sessionManager.userId
        val deletedIds = getDeletedSpotifyPlaylistIds()
        try {
            if (spotifyConnected) {
                val accountId = sessionManager.activeSpotifyAccountId
                    ?: spotifyApi.getUserProfile().getOrNull()?.id?.also {
                        sessionManager.setActiveSpotifyAccountId(it)
                    }
                val previousAccountId = prefs.getString("last_spotify_account_id", null)
                if (!accountId.isNullOrBlank() && accountId != previousAccountId) {
                    // Another account's playlists: only now do the cached ones have to go.
                    if (previousAccountId != null) clearSpotifyCache()
                    prefs.edit().putString("last_spotify_account_id", accountId).apply()
                }

                val playlists = spotifyApi.getUserPlaylists().getOrNull()?.filter { it.id !in deletedIds }.orEmpty()
                if (playlists.isNotEmpty()) {
                    val known = cachedPlaylistDao.getLibrary().associateBy { it.playlistId }
                    cachedPlaylistDao.replaceLibrary(
                        playlists.map { dto ->
                            Playlist(
                                id = dto.id,
                                title = dto.name,
                                description = dto.description,
                                coverUrl = known[dto.id]?.coverUrl?.takeIf { it.isOwnCover() } ?: dto.images.firstOrNull()?.url,
                                ownerName = dto.owner?.displayName,
                                ownerId = dto.owner?.id,
                                trackCount = known[dto.id]?.trackCount ?: 0
                            )
                        }.toLibrary()
                    )
                    if (userId != null) storeLibrary(userId, accountId, playlists)
                    return@withLock
                }
            }

            // Disconnected, or Spotify did not answer: the copy in Supabase
            if (userId != null) {
                val known = cachedPlaylistDao.getLibrary().associateBy { it.playlistId }
                val stored = playlistRemote.spotifyPlaylists(userId).filter { it.playlistId !in deletedIds }.map { dto ->
                    Playlist(
                        id = dto.playlistId,
                        title = dto.name,
                        description = dto.description,
                        coverUrl = dto.displayCoverUrl,
                        ownerName = dto.ownerName,
                        ownerId = known[dto.playlistId]?.ownerId,
                        trackCount = dto.trackCount.takeIf { it > 0 } ?: known[dto.playlistId]?.trackCount ?: 0
                    )
                }
                // Supabase has no order of its own, so the one Spotify gave stays.
                val order = known.keys.withIndex().associate { it.value to it.index }
                if (stored.isNotEmpty()) {
                    cachedPlaylistDao.replaceLibrary(stored.sortedBy { order[it.id] ?: Int.MAX_VALUE }.toLibrary())
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SpotifySync", "Error syncing playlists", e)
        }
    }

    /** Supabase keeps the library of the account that was linked last; only what differs is written. */
    private suspend fun storeLibrary(userId: String, accountId: String?, playlists: List<SpotifyPlaylistDto>) {
        val stored = playlistRemote.spotifyPlaylists(userId).associateBy { it.playlistId }
        val rows = playlists.map { playlist ->
            SupabaseSpotifyPlaylistDto(
                userId = userId,
                playlistId = playlist.id,
                name = playlist.name,
                description = playlist.description,
                image = stored[playlist.id]?.displayCoverUrl?.takeIf { it.isOwnCover() } ?: playlist.images.firstOrNull()?.url,
                ownerName = playlist.owner?.displayName,
                spotifyAccountId = accountId
            )
        }
        val ids = rows.map { it.playlistId }.toSet()
        playlistRemote.deleteSpotifyPlaylists(userId, stored.keys - ids)
        playlistRemote.saveSpotifyPlaylists(rows.filter { row ->
            val old = stored[row.playlistId]
            old == null || row != SupabaseSpotifyPlaylistDto(
                userId = userId, playlistId = old.playlistId, name = old.name, description = old.description, image = old.image,
                ownerName = old.ownerName, spotifyAccountId = old.spotifyAccountId
            )
        })
    }

    override suspend fun forceRefreshSpotifyPlaylist(playlistId: String): Boolean = withContext(Dispatchers.IO) {
        coroutineScope {
            // Name and cover come with the library.
            val library = async { backgroundSyncSpotifyPlaylists() }
            refreshSpotifyTracks(playlistId).also { library.await() }
        }
    }

    private suspend fun spotifyAlbum(title: String, artist: String): com.vibevault.app.domain.model.AlbumDetails? {
        val album = spotifyApi.searchTracks("$title $artist").getOrNull()?.tracks?.items.orEmpty()
            .mapNotNull { it.album }.firstOrNull { it.name.equals(title, ignoreCase = true) } ?: return null
        val tracks = spotifyApi.getAlbumTracks(album.id).getOrNull().orEmpty().toTracks()
        if (tracks.isEmpty()) return null
        return com.vibevault.app.domain.model.AlbumDetails(
            id = "album:$title::$artist",
            title = album.name,
            artist = artist.ifBlank { tracks.first().artist },
            coverUrl = tracks.first().albumImageUrl,
            durationMs = tracks.sumOf { it.durationMs },
            tracks = tracks
        )
    }

    override suspend fun getAlbumDetails(albumId: String): Result<com.vibevault.app.domain.model.AlbumDetails> = runCatching {
        val cleanId = albumId.removePrefix("album:")
        if (spotifyConnected && "::" in cleanId) {
            spotifyAlbum(cleanId.substringBefore("::").trim(), cleanId.substringAfter("::").trim())?.let { return@runCatching it }
        }
        val targetBrowseId = if (cleanId.startsWith("MPREb_") || cleanId.startsWith("OLAK5uy_")) {
            cleanId
        } else {
            val parts = cleanId.split("::")
            val (albumQuery, artistQuery) = if (parts.size >= 2) {
                parts[0].trim() to parts[1].trim()
            } else {
                cleanId.trim() to ""
            }
            if (albumQuery.isBlank() || albumQuery.equals("Unknown Album", ignoreCase = true) || albumQuery.equals("Unknown", ignoreCase = true)) {
                throw IllegalArgumentException("Invalid album query: $cleanId")
            }
            val searchQuery = if (artistQuery.isNotBlank()) "$albumQuery $artistQuery" else albumQuery
            val searchResult = com.music.innertube.YouTube.search(searchQuery, com.music.innertube.YouTube.SearchFilter.FILTER_ALBUM).getOrNull()
            val albumCandidates = searchResult?.items?.filterIsInstance<com.music.innertube.models.AlbumItem>().orEmpty()

            // Strictly match album title and optionally artist name to prevent incorrect album matching
            val matchedAlbum = albumCandidates.firstOrNull { cand ->
                val titleMatches = cand.title.equals(albumQuery, ignoreCase = true) ||
                        cand.title.contains(albumQuery, ignoreCase = true) ||
                        albumQuery.contains(cand.title, ignoreCase = true)
                val artistMatches = artistQuery.isBlank() || cand.artists.orEmpty().any { 
                    it.name.contains(artistQuery, ignoreCase = true) || artistQuery.contains(it.name, ignoreCase = true)
                }
                titleMatches && artistMatches
            } ?: albumCandidates.firstOrNull()

            matchedAlbum?.id ?: throw IllegalArgumentException("Could not resolve YouTube Music album ID for: $cleanId")
        }

        val albumPage = com.music.innertube.YouTube.album(targetBrowseId).getOrThrow()
        val albumItem = albumPage.album
        val tracks = albumPage.songs.map { song ->
            Track(
                id = song.id,
                title = song.title,
                artist = song.artists.joinToString(", ") { it.name },
                album = albumItem.title,
                albumImageUrl = albumItem.thumbnail,
                durationMs = (song.duration ?: 0) * 1000L,
                source = "youtube",
                albumId = targetBrowseId,
                artistId = song.artists.firstOrNull()?.id,
                isVideo = false
            )
        }
        val otherVersions = albumPage.otherVersions.map { other ->
            com.vibevault.app.domain.model.Album(
                id = other.id,
                title = other.title,
                artist = other.artists?.joinToString(", ") { it.name } ?: "",
                coverUrl = other.thumbnail,
                releaseDate = other.year?.toString() ?: ""
            )
        }
        com.vibevault.app.domain.model.AlbumDetails(
            id = targetBrowseId,
            title = albumItem.title,
            artist = albumItem.artists?.joinToString(", ") { it.name } ?: "Unknown",
            year = albumItem.year?.toString(),
            albumImageUrl = albumItem.thumbnail,
            playlistId = albumItem.playlistId,
            tracks = tracks,
            description = albumPage.description,
            otherVersions = otherVersions
        )
    }

    override suspend fun resolveTrackLinks(trackId: String): Result<Track> = withContext(Dispatchers.IO) {
        runCatching {
            // YouTube knows no Spotify ids: it would answer with some other song.
            if (isSpotifyId(trackId)) return@runCatching listOf(spotifyApi.getTrack(trackId).getOrThrow()).toTracks().first()
            val watchEndpoint = com.music.innertube.models.WatchEndpoint(videoId = trackId)
            val nextResult = com.music.innertube.YouTube.next(watchEndpoint).getOrThrow()
            val song = nextResult.items.firstOrNull { it.id == trackId }
                ?: nextResult.items.firstOrNull()
                ?: throw IllegalStateException("No watch queue entry found for $trackId")
            val isVideoSong = song.isVideoSong
            Track(
                id = song.id,
                title = song.title,
                artist = song.artists.joinToString(", ") { it.name },
                album = if (isVideoSong) "" else (song.album?.name ?: ""),
                albumImageUrl = song.thumbnail,
                durationMs = (song.duration ?: 0) * 1000L,
                source = "youtube",
                albumId = if (isVideoSong) null else song.album?.id,
                artistId = song.artists.firstOrNull()?.id,
                isVideo = isVideoSong
            )
        }
    }
}
