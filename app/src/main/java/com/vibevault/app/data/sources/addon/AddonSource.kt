/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.sources.addon

import com.music.jiosaavn.matcher.SaavnMatcher
import com.music.jiosaavn.models.SaavnAlbum
import com.music.jiosaavn.models.SaavnArtistItem
import com.music.jiosaavn.models.SaavnArtists
import com.music.jiosaavn.models.SaavnSong
import com.vibevault.app.data.sources.SourceCapabilities
import com.vibevault.app.data.sources.SourceConfig
import com.vibevault.app.data.sources.SourceHealth
import com.vibevault.app.data.youtube.isConfidentSaavnMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class AddonPlayable(val url: String, val headers: Map<String, String>)

/** The add-on's row for the wanted recording, judged like a JioSaavn match; null unless it is certain. */
internal fun matchAddonTrack(tracks: List<AddonTrack>, target: SaavnMatcher.Target): AddonTrack? {
    val songs = tracks.filter { it.id.isNotBlank() }.map { track ->
        track to SaavnSong(
            id = track.id,
            name = track.title,
            duration = track.durationSec,
            artists = SaavnArtists(primary = listOf(SaavnArtistItem(name = track.artist))),
            album = SaavnAlbum(name = track.album),
        )
    }
    val certain = songs.filter { (track, song) ->
        if (song.duration != null && target.durationSec != null) {
            isConfidentSaavnMatch(song, target)
        } else {
            // Without a length to compare, only the same title by the same artist will do.
            SaavnMatcher.sharesArtist(target.artist, track.artist) &&
                SaavnMatcher.searchableTitle(target.title, target.artist) ==
                SaavnMatcher.searchableTitle(track.title, track.artist)
        }
    }
    val best = SaavnMatcher.best(certain.map { it.second }, target) ?: return null
    return certain.first { it.second === best }.first
}

/** One add-on server: its health check, and the stream it has for a song. */
class AddonSource(
    val config: SourceConfig,
    onStatusChanged: (() -> Unit)? = null,
) {
    private val client = AddonClient(config.baseUrl, onStatusChanged)

    /** What the last request while playing said, when that was a failure. */
    internal fun runtimeHealth(): SourceHealth? {
        val error = client.lastRuntimeError ?: return null
        return if (client.lastSuccessAtMs > client.lastErrorAtMs) null else error.toHealth()
    }

    internal suspend fun find(target: SaavnMatcher.Target, tier: String): AddonPlayable? = withContext(Dispatchers.IO) {
        if (client.isCoolingDown()) return@withContext null
        val track = SaavnMatcher.queries(target).firstNotNullOfOrNull { query ->
            matchAddonTrack(client.search(query, tier).getOrNull().orEmpty(), target)
        } ?: return@withContext null
        val answer = client.stream(track.id, tier).getOrNull()
        playable(track, answer)
    }

    private fun playable(track: AddonTrack, answer: AddonStream?): AddonPlayable? {
        if (answer?.isEncrypted == true || answer?.transport != null) return null
        val raw = answer?.resolvedStreamUrl ?: track.streamURL ?: return null
        if (raw.startsWith("data:", ignoreCase = true)) return null
        return AddonPlayable(absolute(raw), answer?.headers.orEmpty())
    }

    private fun absolute(url: String) = if (url.startsWith("/")) client.baseUrl + url else url

    /** Manifest and one search. [deep] also opens the audio of a few results, for a server that is being added. */
    internal suspend fun check(deep: Boolean): Pair<SourceHealth, SourceCapabilities> = withContext(Dispatchers.IO) {
        val base = config.baseUrl.toHttpUrlOrNull()
            ?: return@withContext SourceHealth.Rejected("Invalid add-on URL") to capabilities(null, emptyList())
        if (!AddonClient.isAllowedUrlScheme(base)) {
            return@withContext SourceHealth.Rejected("The address must start with https://") to capabilities(null, emptyList())
        }

        val manifestResult = client.manifest(forceRefresh = true)
        val manifest = manifestResult.getOrNull()
        if (manifest != null && manifest.resources.isNotEmpty() && !manifest.isPlayable) {
            return@withContext SourceHealth.Rejected("This add-on can't search for songs") to capabilities(manifest, emptyList())
        }
        val manifestError = manifestResult.exceptionOrNull()
        if ((manifestError as? AddonClient.HttpStatusException)?.code in setOf(401, 403)) {
            return@withContext AddonClient.describeError(manifestError!!).toHealth() to capabilities(null, emptyList())
        }

        // Servers without a manifest are fine as long as their search works.
        var tracks = client.probeSearchTracks().getOrElse { error ->
            return@withContext AddonClient.describeError(error, "Search failed").toHealth() to capabilities(manifest, emptyList())
        }
        val name = manifest?.let { listOf(it.displayName, it.version.ifBlank { null }?.let { v -> "v$v" }) }
            ?.filterNot { it.isNullOrBlank() }?.joinToString(" ")?.ifBlank { null }
        if (!deep) return@withContext SourceHealth.Ok(name) to capabilities(manifest, tracks)

        if (tracks.isEmpty()) {
            tracks = client.search("love", AddonClient.TIER_LOSSLESS, skipCache = true, bypassCooldown = true).getOrNull().orEmpty()
        }
        val health = openSome(tracks.filter { it.id.isNotBlank() }.distinctBy { it.id }.take(STREAMS_TO_OPEN)) ?: SourceHealth.Ok(name)
        health to capabilities(manifest, tracks)
    }

    /** Null when the audio of one of [tracks] opens and no two songs share a file. */
    private suspend fun openSome(tracks: List<AddonTrack>): SourceHealth? = coroutineScope {
        if (tracks.isEmpty()) return@coroutineScope SourceHealth.Rejected("Search returned no songs")
        val opened = tracks.map { track ->
            async {
                withTimeoutOrNull(STREAM_CHECK_MS) {
                    val result = client.stream(track.id, AddonClient.TIER_LOSSLESS, retryTransient5xx = false)
                    val error = result.exceptionOrNull()
                    val stream = playable(track, result.getOrNull())
                    when {
                        stream != null -> stream.url to inspect(track, result.getOrNull(), stream)
                        error != null -> null to AddonClient.describeError(error, "Stream check failed").toHealth()
                        else -> null to SourceHealth.Rejected("The add-on gave no audio file that can be played")
                    }
                } ?: (null to SourceHealth.Unreachable("Stream check timed out"))
            }
        }.awaitAll()
        val urls = opened.mapNotNull { it.first }
        if (urls.size != urls.distinct().size) {
            SourceHealth.Rejected("The add-on returns the same audio for different songs")
        } else if (opened.any { it.second == null }) {
            null
        } else {
            opened.first().second
        }
    }

    private suspend fun inspect(track: AddonTrack, answer: AddonStream?, stream: AddonPlayable): SourceHealth? {
        val codec = answer?.statedCodec ?: answer?.statedContainer ?: losslessCodecFromUri(stream.url) ?: track.format
        val lossless = !isKnownLossyMime(codec) && (isLosslessMime(codec) || answer?.isLossless ?: track.isLossless)
        return client.inspectAudioStream(stream.url, stream.headers, codec, lossless)?.toHealth()
    }

    private fun capabilities(manifest: AddonManifest?, tracks: List<AddonTrack>): SourceCapabilities {
        val hiRes = manifest?.supportsHiRes == true || tracks.any { it.isHiRes }
        return SourceCapabilities(
            lossless = hiRes || manifest?.supportsLossless == true || tracks.any { it.isLossless },
            hiRes = hiRes,
            dolbyAtmos = manifest?.supportsDolbyAtmos == true || tracks.any { it.isDolbyAtmos },
            downloads = manifest?.downloadsAllowed ?: true,
        )
    }

    private companion object {
        const val STREAMS_TO_OPEN = 3
        const val STREAM_CHECK_MS = 12_000L
    }
}

internal fun AddonClient.Companion.ErrorSummary.toHealth(): SourceHealth =
    if (isRejected) SourceHealth.Rejected(reason) else SourceHealth.Unreachable(reason)
