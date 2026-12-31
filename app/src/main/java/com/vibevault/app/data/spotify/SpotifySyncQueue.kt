package com.vibevault.app.data.spotify

import com.music.spotify.Spotify
import io.github.jan.supabase.exceptions.RestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/** A change made here that Spotify still has to be told. */
@Serializable
internal data class SpotifyWrite(
    val kind: Kind,
    val trackId: String,
    val playlistId: String? = null,
    /** The account it was made for: another one must not get it. */
    val accountId: String? = null,
    val attempts: Int = 0,
) {
    enum class Kind { LIKE, UNLIKE, ADD, REMOVE }

    fun sameTarget(other: SpotifyWrite) = trackId == other.trackId && playlistId == other.playlistId
}

/** Likes and playlist changes on their way to Spotify (or to its playlists' copy in Supabase), kept in [file] so that a closed app or a lost network drops none. */
internal class SpotifySyncQueue(private val file: File, private val send: suspend (SpotifyWrite) -> Unit) {
    private val format = Json { ignoreUnknownKeys = true }
    private val draining = Mutex()
    private var writes: List<SpotifyWrite>? = null

    /** The newest change to a song wins: like, unlike, like again sends one like. */
    @Synchronized
    fun add(write: SpotifyWrite) = save(pending().filterNot { it.sameTarget(write) } + write)

    @Synchronized
    fun clear() = save(emptyList())

    @Synchronized
    fun pending(): List<SpotifyWrite> = writes ?: runCatching {
        format.decodeFromString(ListSerializer(SpotifyWrite.serializer()), file.readText())
    }.getOrDefault(emptyList()).also { writes = it }

    /** Sends what waits, oldest first; false when something is left for later. */
    suspend fun drain(): Boolean = draining.withLock { sendAll() }

    private suspend fun sendAll(): Boolean {
        while (true) {
            val write = pending().firstOrNull() ?: return true
            try {
                send(write)
                replace(write, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = (e as? Spotify.SpotifyException)?.statusCode ?: (e as? RestException)?.statusCode
                val hopeless = code == 403 || code == 404 || (code != null && write.attempts >= MAX_ATTEMPTS)
                Logbook.log("sync ${write.kind} failed (${e.message})" + if (hopeless) ", dropped" else ", kept")
                replace(write, if (hopeless) null else write.copy(attempts = write.attempts + 1))
                if (!hopeless) return false
            }
        }
    }

    /** By identity: a newer change to the same song may have taken its place while it was sent. */
    @Synchronized
    private fun replace(old: SpotifyWrite, new: SpotifyWrite?) =
        save(pending().mapNotNull { if (it === old) new else it })

    private fun save(next: List<SpotifyWrite>) {
        writes = next
        runCatching {
            file.parentFile?.mkdirs()
            val part = File(file.path + ".part")
            part.writeText(format.encodeToString(ListSerializer(SpotifyWrite.serializer()), next))
            if (!part.renameTo(file)) { file.delete(); part.renameTo(file) }
        }
    }

    private companion object { const val MAX_ATTEMPTS = 10 }
}
