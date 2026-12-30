// Adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.vibevault.app.data.spotify

import com.music.spotify.SpotifyHashProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Base64

/**
 * Keeps [SpotifyHashProvider] in step with Spotify's releases, from public files only: the
 * open.spotify.com page names its build and lists its JS bundles; each bundle defines operations
 * as `new X("name","query","hash")`.
 */
class GqlOpsUpdater(private val http: OkHttpClient, private val cache: File, private val userAgent: String) {
    private val checked = File(cache.path + ".checked")

    /** Applies the table kept from the last [refresh], if any. */
    fun loadCached() {
        val ops = runCatching { Json.parseToJsonElement(cache.readText()).jsonObject["operations"]?.jsonObject }.getOrNull() ?: return
        apply(ops.mapValues { it.value.jsonPrimitive.content }, SpotifyHashProvider.HashSource.CACHED)
    }

    /** Spotify ships a build about once a day: a look every [CHECK_GAP_MS] is enough. */
    fun due(now: Long = System.currentTimeMillis()): Boolean {
        val last = runCatching { checked.readText().trim().toLong() }.getOrNull() ?: return true
        return now - last !in 0 until CHECK_GAP_MS
    }

    /**
     * Reads the current build's hashes when the build changed; true when a new table was applied.
     * [bundlesAllowed] false (a metered network) leaves a new build for the next look: its bundles are ~6 MB.
     */
    suspend fun refresh(bundlesAllowed: Boolean, now: Long = System.currentTimeMillis()): Boolean = withContext(Dispatchers.IO) {
        val html = get("https://open.spotify.com/")
        val urls = bundleUrls(html)
        if (urls.isEmpty()) return@withContext false
        // Without a readable build id the bundle set stands in for it, or every start would read them all.
        val build = buildVersion(html) ?: urls.sorted().joinToString("\n").hashCode().toString()
        val known = runCatching { Json.parseToJsonElement(cache.readText()).jsonObject["build"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (build == known) { markChecked(now); return@withContext false }
        if (!bundlesAllowed) return@withContext false
        val gate = Semaphore(6)
        val found = coroutineScope {
            urls.map { url -> async { gate.withPermit { runCatching { operations(get(url)) }.getOrDefault(emptyMap()) } } }.awaitAll()
        }.fold(emptyMap<String, String>()) { all, some -> all + some }
        // A partial download must not count as the new build.
        val wanted = SpotifyHashProvider.getAll().keys
        if (wanted.count { it in found } < wanted.size / 2) return@withContext false
        apply(found, SpotifyHashProvider.HashSource.REMOTE)
        cache.parentFile?.mkdirs()
        cache.writeText(buildJsonObject {
            put("build", build)
            put("operations", JsonObject(found.filterKeys { it in wanted }.mapValues { JsonPrimitive(it.value) }))
        }.toString())
        markChecked(now)
        true
    }

    private fun apply(ops: Map<String, String>, source: SpotifyHashProvider.HashSource) {
        val result = SpotifyHashProvider.updateHashes(
            ops.mapValues { (name, hash) ->
                SpotifyHashProvider.RemoteHashEntry(hash, SpotifyHashProvider.getAll()[name]?.hash?.takeIf { it != hash })
            },
            source,
        )
        Logbook.log("GraphQL hashes ($source): ${result.updated} updated, ${result.unchanged} unchanged")
    }

    private fun markChecked(now: Long) { runCatching { cache.parentFile?.mkdirs(); checked.writeText(now.toString()) } }

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).header("User-Agent", userAgent).build()).execute().use {
            check(it.isSuccessful) { "HTTP ${it.code} for $url" }
            it.body.string()
        }

    companion object {
        const val CHECK_GAP_MS = 6 * 3_600_000L
        private val BUNDLE = Regex("https://open\\.spotifycdn\\.com/cdn/build/web-player/[^\"']+?\\.js")
        private val OP = Regex("new [\\w$]+(?:\\.[\\w$]+)?\\(\"(\\w+)\",\"(query|mutation|subscription)\",\"([0-9a-f]{64})\"")

        /** The operations a bundle defines: name to persisted hash. */
        fun operations(js: String): Map<String, String> = OP.findAll(js).associate { it.groupValues[1] to it.groupValues[3] }

        fun bundleUrls(html: String): Set<String> =
            BUNDLE.findAll(html).map { it.value }.toSet() +
                script(html, "__CDN_FILE_URLS__")?.values.orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .filter { it.endsWith(".js") && BUNDLE.matches(it) }

        fun buildVersion(html: String): String? = (script(html, "appServerConfig")?.get("buildVersion") as? JsonPrimitive)?.contentOrNull

        /** `<script id="...">base64 JSON</script>` blocks of the page. */
        private fun script(html: String, id: String): JsonObject? {
            val raw = Regex("<script id=\"$id\"[^>]*>([^<]+)</script>").find(html)?.groupValues?.get(1)?.trim() ?: return null
            return runCatching { Json.parseToJsonElement(String(Base64.getDecoder().decode(raw))).jsonObject }
                .recoverCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
        }
    }
}
