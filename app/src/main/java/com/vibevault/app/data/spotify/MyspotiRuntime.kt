// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.music.spotify.SpotifyAuth
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.remote.api.SpotifyApiService
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

internal object Logbook {
    fun log(message: String) { Log.d("Myspoti", message) }
}

/**
 * Everything Spotify needs while it is connected: the web player, its connections and identity, a
 * token that is renewed before it ends, up-to-date GraphQL hashes and the writes waiting to be sent.
 * Not connected, none of it exists.
 */
@Singleton
class MyspotiRuntime @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionManager: SessionManager,
    private val api: SpotifyApiService,
    private val metadata: SpotifyStreamResolver,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val started = AtomicBoolean(false)
    private val folder = File(context.filesDir, "spotify")

    private val fingerprint by lazy { Fingerprint.of(context) }

    /** One pool for the web player's relayed requests and the hash updates: HTTP/2 to Spotify stays open. */
    private val http by lazy {
        OkHttpClient.Builder()
            .addInterceptor(SpotifyCompression.interceptor)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }

    private val hostHolder = lazy { WebPlayerHost(context, fingerprint, http, ::onSignedIn) }

    /** The hidden player. Ask for it only while Spotify is connected; use it on the main thread. */
    val host: WebPlayerHost by hostHolder

    private val writes = SpotifySyncQueue(File(folder, "pending-writes.json"), ::send)

    /** Starts following the connection; safe to call often. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            sessionManager.isSpotifyConnected.collectLatest { connected ->
                if (connected) runConnected() else stop()
            }
        }
    }

    private suspend fun runConnected() = coroutineScope {
        launch { keepTokenFresh() }
        launch { updateHashes() }
        launch { writes.drain() }
    }

    private suspend fun stop() {
        if (hostHolder.isInitialized()) withContext(Dispatchers.Main) { host.shutdown() }
        writes.clear()
        AdBlock.premium = null
    }

    /** Renews the token ahead of its end, so that no request has to wait for a 401 first. */
    private suspend fun keepTokenFresh() {
        while (true) {
            delay((sessionManager.spotifyTokenExpiryMs - System.currentTimeMillis() - RENEW_AHEAD_MS).coerceAtLeast(0L))
            val renewed = sessionManager.refreshSpotifyToken() != null
            delay(if (renewed) MIN_RENEW_GAP_MS else RETRY_MS)
        }
    }

    private suspend fun updateHashes() {
        val updater = GqlOpsUpdater(http, File(folder, "gql-ops.json"), fingerprint.userAgent)
        updater.loadCached()
        if (!updater.due()) return
        try {
            val metered = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true
            updater.refresh(bundlesAllowed = !metered)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logbook.log("hash update failed: ${e.message}")
        }
    }

    /** The user signed in on the player's own page: its cookie replaces the one that had ended. */
    private fun onSignedIn(spDc: String) {
        if (spDc == sessionManager.spotifySpDc) return
        scope.launch {
            val token = SpotifyAuth.fetchAccessToken(spDc).getOrNull() ?: return@launch
            if (!sessionManager.isSpotifyConnected.value) return@launch
            sessionManager.saveSpotifyCookieSession(spDc = spDc, accessToken = token.accessToken, expiresAtMs = token.accessTokenExpirationTimestampMs)
            api.getUserProfile().getOrNull()?.let { sessionManager.setActiveSpotifyAccountId(it.id) }
        }
    }

    // ── Changes made here, on their way to Spotify ─────────────────────────────

    fun syncLikeTrack(trackId: String, liked: Boolean) =
        enqueue(if (liked) SpotifyWrite.Kind.LIKE else SpotifyWrite.Kind.UNLIKE, trackId, null)

    fun syncAddTrackToPlaylist(playlistId: String, trackId: String) = enqueue(SpotifyWrite.Kind.ADD, trackId, playlistId)

    fun syncRemoveTrackFromPlaylist(playlistId: String, trackId: String) = enqueue(SpotifyWrite.Kind.REMOVE, trackId, playlistId)

    private fun enqueue(kind: SpotifyWrite.Kind, trackId: String, playlistId: String?) {
        if (!sessionManager.isSpotifyConnected.value || !isSpotifyId(trackId)) return
        writes.add(SpotifyWrite(kind, trackId, playlistId, sessionManager.activeSpotifyAccountId))
        scope.launch { writes.drain() }
    }

    /** Sends what an earlier run could not; false when it has to be tried again. */
    suspend fun flushSync(): Boolean = !sessionManager.isSpotifyConnected.value || writes.drain()

    /** Songs whose like or unlike Spotify has not heard of yet. */
    fun pendingLikeChanges(): Set<String> = writes.pending().filter { it.playlistId == null }.map { it.trackId }.toSet()

    private suspend fun send(write: SpotifyWrite) {
        val account = sessionManager.activeSpotifyAccountId
        if (write.accountId != null && account != null && write.accountId != account) return
        val playlist = write.playlistId.orEmpty()
        when (write.kind) {
            SpotifyWrite.Kind.LIKE -> api.setSaved(write.trackId, true)
            SpotifyWrite.Kind.UNLIKE -> api.setSaved(write.trackId, false)
            // The attempt that failed may still have arrived: look before adding the song twice.
            SpotifyWrite.Kind.ADD ->
                if (write.attempts > 0 && api.playlistContains(playlist, write.trackId).getOrThrow()) Result.success(Unit)
                else api.addToPlaylist(playlist, write.trackId)
            SpotifyWrite.Kind.REMOVE -> api.removeFromPlaylist(playlist, write.trackId)
        }.getOrThrow()
    }

    /** Song, artist and search data, and the player page's own cache. Sign-ins and waiting changes stay. */
    suspend fun clearAllCaches() {
        metadata.clear()
        if (hostHolder.isInitialized()) withContext(Dispatchers.Main) { host.clearCache() }
    }

    private companion object {
        const val RENEW_AHEAD_MS = 5 * 60_000L
        const val MIN_RENEW_GAP_MS = 60_000L
        const val RETRY_MS = 5 * 60_000L
    }
}
