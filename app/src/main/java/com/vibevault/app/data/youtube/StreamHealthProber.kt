package com.vibevault.app.data.youtube

import com.music.innertube.YouTube
import com.vibevault.app.network.StreamNetwork
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.IOException
import kotlin.coroutines.resume

/**
 * Modeled after Obsidian-Music's StreamHealthProber:
 * Verifies resolved media URLs with a bounded Range request before handing them
 * to ExoPlayer or storing them in StreamUrlCache.
 */
object StreamHealthProber {

    private const val TAG = "StreamProber"
    private const val AUTH_BOUNDARY_BYTES = 1024L * 1024L
    private const val PROBE_READ_BYTES = 4L * 1024L
    private val REFUSAL_STATUSES = setOf(401, 403, 404, 410)
    private const val WEB_MAX_RANGE_BYTES = 10L * 1024L * 1024L

    enum class Verdict {
        OK,
        REFUSED,
        UNREACHABLE,
    }

    @Volatile
    internal var enabled: Boolean = true

    fun maxRangeBytesForStreamUrl(url: String): Long {
        val c = url.toHttpUrlOrNull()?.queryParameter("c")?.uppercase().orEmpty()
        return if (c.startsWith("WEB") || c.startsWith("TVHTML5") || c == "MWEB") {
            WEB_MAX_RANGE_BYTES
        } else {
            Long.MAX_VALUE
        }
    }

    /** Cancelling the caller aborts the HTTP call. */
    suspend fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        isHls: Boolean = false,
    ): Verdict {
        if (!enabled) return Verdict.OK
        val parsed = url.toHttpUrlOrNull() ?: return Verdict.REFUSED
        if (parsed.scheme != "http" && parsed.scheme != "https") return Verdict.OK

        val reqBuilder = Request.Builder().url(parsed)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        // Only web clients carry browser cookies; on a native client they get the request distrusted.
        if (headers.containsKey("Origin") && !headers.containsKey("Cookie")) {
            YouTube.cookie?.takeIf { it.isNotBlank() }?.let { reqBuilder.header("Cookie", it) }
        }

        val clen = parsed.queryParameter("clen")?.toLongOrNull()
        if (!isHls) {
            val start = if (clen != null && clen > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) {
                AUTH_BOUNDARY_BYTES
            } else {
                0L
            }
            val maxWindow = maxRangeBytesForStreamUrl(url)
            val rangeHeader = when {
                maxWindow != Long.MAX_VALUE -> {
                    val end = minOf(start + maxWindow, clen ?: Long.MAX_VALUE) - 1L
                    "bytes=$start-$end"
                }
                clen != null && clen > start -> "bytes=$start-${clen - 1L}"
                else -> "bytes=$start-"
            }
            reqBuilder.header("Range", rangeHeader)
        }

        val call = StreamNetwork.probeClient.newCall(reqBuilder.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    Timber.tag(TAG).w("Probe exception for host=${parsed.host}: ${e.message}")
                    continuation.resume(Verdict.UNREACHABLE)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resume(judge(response, isHls, clen))
                }
            })
        }
    }

    private fun judge(response: Response, isHls: Boolean, clen: Long?): Verdict {
        val parsed = response.request.url
        return try {
            response.use { resp ->
                val code = resp.code
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (code in REFUSAL_STATUSES) {
                    Timber.tag(TAG).w("Probe refused HTTP $code for host=${parsed.host} c=${parsed.queryParameter("c")} itag=${parsed.queryParameter("itag")}")
                    return Verdict.REFUSED
                }
                if (code !in 200..299 && code != 416) {
                    Timber.tag(TAG).w("Probe unreachable HTTP $code for host=${parsed.host}")
                    return Verdict.UNREACHABLE
                }

                val validMime = if (isHls) {
                    contentType.contains("mpegurl") ||
                        contentType.contains("m3u8") ||
                        contentType.startsWith("text/") ||
                        contentType.startsWith("application/")
                } else {
                    contentType.startsWith("audio/") ||
                        contentType.startsWith("video/") ||
                        contentType.contains("octet-stream")
                }
                if (contentType.isNotEmpty() && !validMime) {
                    Timber.tag(TAG).w("Probe rejected non-audio content-type '$contentType' for host=${parsed.host}")
                    return Verdict.REFUSED
                }

                if (!isHls) {
                    val remaining = if (clen != null) {
                        val start = if (clen > AUTH_BOUNDARY_BYTES + PROBE_READ_BYTES) AUTH_BOUNDARY_BYTES else 0L
                        (clen - start).coerceAtLeast(1L)
                    } else {
                        PROBE_READ_BYTES
                    }
                    val bytesNeeded = minOf(PROBE_READ_BYTES, remaining)
                    val gotBytes = resp.body?.source()?.request(bytesNeeded) == true
                    if (!gotBytes) {
                        Timber.tag(TAG).w("Probe stalled before reading ${bytesNeeded}B from host=${parsed.host}")
                        return Verdict.UNREACHABLE
                    }
                }
                Verdict.OK
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w("Probe exception for host=${parsed.host}: ${e.message}")
            Verdict.UNREACHABLE
        }
    }
}
