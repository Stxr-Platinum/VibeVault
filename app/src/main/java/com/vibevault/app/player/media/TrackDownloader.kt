package com.vibevault.app.player.media

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.vibevault.app.data.youtube.StreamHealthProber
import com.vibevault.app.domain.model.Track
import com.vibevault.app.extensions.toMediaItem
import com.vibevault.app.network.StreamNetwork
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

private const val WEBM_MAGIC = 0x1A45DFA3
private val UnsafeFileChars = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

/** "Artist - Title" plus the extension that fits the stream, judged by its first four bytes. */
internal fun downloadFileName(artist: String, title: String, head: ByteArray): String {
    val magic = head.take(4).fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
    val extension = when {
        magic == WEBM_MAGIC -> "webm"
        magic == 0x664C6143 -> "flac" // fLaC
        magic == 0x4F676753 -> "ogg" // OggS
        magic == 0x52494646 -> "wav" // RIFF
        magic ushr 8 == 0x494433 || magic ushr 21 == 0x7FF && magic ushr 17 and 3 != 0 -> "mp3" // ID3 or an MPEG frame
        else -> "m4a"
    }
    // File names are limited to 255 bytes, and a character can take three.
    val name = "$artist - $title".replace(UnsafeFileChars, "_").take(80).trim(' ', '.')
    return "$name.$extension"
}

@UnstableApi
@Singleton
class TrackDownloader @Inject constructor(
    @ApplicationContext private val context: Context,
    streamResolver: StreamResolver,
) {
    private val sourceFactory = ResolvingDataSource.Factory(
        ChunkedDataSource.Factory(
            upstream = OkHttpDataSource.Factory(StreamNetwork.sharedClient),
            chunkBytesProvider = { 512L * 1024L },
            maxRangeBytesProvider = StreamHealthProber::maxRangeBytesForStreamUrl,
            onStreamRefused = { url, _ -> streamResolver.onStreamRefused(url) },
        ),
        streamResolver::resolveForDownload,
    )

    /** Saves [track] into [folder], a tree from the system folder picker, and returns the file name. */
    // shortcut: stops when the app is closed, move to WorkManager when downloads need a queue or progress.
    suspend fun download(track: Track, folder: Uri): String = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val source = sourceFactory.createDataSource()
        var created: Uri? = null
        try {
            val length = source.open(DataSpec(requireNotNull(track.toMediaItem().localConfiguration).uri))
            val buffer = ByteArray(64 * 1024)
            var filled = 0
            while (filled < 4) {
                val read = source.read(buffer, filled, buffer.size - filled)
                if (read == C.RESULT_END_OF_INPUT) throw IOException("Empty stream")
                filled += read
            }
            val name = downloadFileName(track.artist, track.title, buffer)
            val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            // A generic type, because with an audio type some providers add a second extension.
            val file = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
                ?: throw IOException("Could not create $name")
            created = file
            var written = 0L
            (resolver.openOutputStream(file) ?: throw IOException("Could not open $name")).use { output ->
                while (filled != C.RESULT_END_OF_INPUT) {
                    ensureActive()
                    output.write(buffer, 0, filled)
                    written += filled
                    filled = source.read(buffer, 0, buffer.size)
                }
            }
            if (written < length) throw IOException("Stream ended early")
            name
        } catch (e: Throwable) {
            created?.let { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
            throw e
        } finally {
            runCatching { source.close() }
        }
    }
}
