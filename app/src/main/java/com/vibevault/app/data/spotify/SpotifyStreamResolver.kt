// Cache layout follows Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What Spotify says about songs, artists and searches, read once: memory first, then disk, then the
 * network, with concurrent requests for the same thing sharing one. The audio itself comes from the
 * Web Player ([WebPlayerHost]), never from here.
 */
@Singleton
class SpotifyStreamResolver internal constructor(
    private val dir: File,
    private val clock: () -> Long,
    private val maxBytes: Long = MAX_BYTES,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(File(context.cacheDir, "spotify/metadata"), System::currentTimeMillis)

    private class Entry(val json: String, val savedAt: Long)

    private val flights = SingleFlight<String, Any?>(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val format = Json { ignoreUnknownKeys = true }
    private val memory = LinkedHashMap<String, Entry>(64, 0.75f, true)
    private var memoryBytes = 0L

    /**
     * The value under [key] when it is younger than [ttlMs], else what [fetch] returns. A failed
     * [fetch] falls back to the old value if there is one.
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T> resolve(key: String, serializer: KSerializer<T>, ttlMs: Long, fetch: suspend () -> T): T =
        flights.run(key) {
            val old = read(key)
            val oldValue = old?.let { runCatching { format.decodeFromString(serializer, it.json) }.getOrNull() }
            if (oldValue != null && clock() - old.savedAt in 0 until ttlMs) return@run oldValue
            try {
                fetch().also { write(key, format.encodeToString(serializer, it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                oldValue ?: throw e
            }
        } as T

    suspend fun clear() = withContext(Dispatchers.IO) {
        synchronized(memory) { memory.clear(); memoryBytes = 0 }
        dir.listFiles()?.forEach { it.delete() }
        Unit
    }

    private fun read(key: String): Entry? {
        synchronized(memory) { memory[key] }?.let { return it }
        val file = fileOf(key)
        val json = runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return Entry(json, file.lastModified()).also { remember(key, it) }
    }

    private fun write(key: String, json: String) {
        val now = clock()
        remember(key, Entry(json, now))
        runCatching {
            dir.mkdirs()
            val file = fileOf(key)
            val part = File(dir, file.name + ".part")
            part.writeText(json)
            part.setLastModified(now)
            if (!part.renameTo(file)) { file.delete(); part.renameTo(file) }
            trimDisk()
        }
    }

    private fun remember(key: String, entry: Entry) = synchronized(memory) {
        memory.put(key, entry)?.let { memoryBytes -= it.json.length * 2L }
        memoryBytes += entry.json.length * 2L
        val oldest = memory.entries.iterator()
        while (memoryBytes > maxBytes && oldest.hasNext()) {
            memoryBytes -= oldest.next().value.json.length * 2L
            oldest.remove()
        }
    }

    private var written = 0

    /** Listing the folder at every write would cost more than the space it saves. */
    @Synchronized
    private fun trimDisk() {
        if (written++ % 50 != 0) return
        val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        for (file in files) {
            if (size <= maxBytes) break
            size -= file.length()
            file.delete()
        }
    }

    private fun fileOf(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return File(dir, hash.joinToString("") { "%02x".format(it) })
    }

    companion object {
        const val MAX_BYTES = 50L * 1024 * 1024
    }
}
