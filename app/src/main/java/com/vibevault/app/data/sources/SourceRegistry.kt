/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.sources

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.vibevault.app.constants.AddonSourcesKey
import com.vibevault.app.constants.EnableSaavnStreamingKey
import com.vibevault.app.constants.SourceOrderKey
import com.vibevault.app.constants.SpotifySourceKey
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.sources.addon.AddonClient
import com.vibevault.app.data.sources.addon.AddonSource
import com.vibevault.app.data.sources.addon.DetectedFormat
import com.vibevault.app.data.sources.addon.SourceFormats
import com.vibevault.app.utils.dataStore
import com.vibevault.app.utils.get
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

const val JIOSAAVN_SOURCE = "jiosaavn"
const val YOUTUBE_SOURCE = "youtube"

private val json = Json { ignoreUnknownKeys = true }

private fun addonsIn(prefs: Preferences): List<SourceConfig> =
    prefs[AddonSourcesKey]?.let { runCatching { json.decodeFromString<List<SourceConfig>>(it) }.getOrNull() }.orEmpty()

/** Every source in the user's order. One the saved order does not name yet, a new add-on, comes first. */
internal fun sourcesIn(prefs: Preferences): List<SourceConfig> {
    val order = prefs[SourceOrderKey].orEmpty().split(',')
    val all = addonsIn(prefs) +
        SourceConfig(JIOSAAVN_SOURCE, SourceKind.JIOSAAVN, "JioSaavn", enabled = prefs[EnableSaavnStreamingKey] ?: true) +
        SourceConfig(YOUTUBE_SOURCE, SourceKind.YOUTUBE, "YouTube Music")
    return all.sortedBy { order.indexOf(it.id) }
}

/** What song details call the source [id]; null when no source with that id is left. */
internal fun List<SourceConfig>.playbackLabel(id: String): String? = when (id) {
    JIOSAAVN_SOURCE -> "stream"
    YOUTUBE_SOURCE -> "YouTube"
    else -> find { it.id == id }?.displayName
}

/** The same address however it was typed. */
internal fun canonicalUrl(raw: String): String {
    val url = AddonClient.normalizeStoredUrl(raw)
    return (url.toHttpUrlOrNull()?.toString() ?: url).trimEnd('/').lowercase(Locale.ROOT)
}

/**
 * Where songs are streamed from and in which order. Spotify stands apart: its songs play in its own player,
 * or from these sources when it is switched off or not connected.
 */
@Singleton
class SourceRegistry internal constructor(
    private val store: DataStore<Preferences>,
    isSpotifyConnected: StateFlow<Boolean>,
    spotifyWasOn: Boolean,
    scope: CoroutineScope,
) {
    @Inject constructor(@ApplicationContext context: Context, sessionManager: SessionManager) : this(
        store = context.dataStore,
        isSpotifyConnected = sessionManager.isSpotifyConnected,
        spotifyWasOn = context.dataStore.get(SpotifySourceKey, true),
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    )

    val sources: StateFlow<List<SourceConfig>> =
        store.data.map(::sourcesIn).distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, emptyList())

    val spotifyOn: StateFlow<Boolean> =
        store.data.map { it[SpotifySourceKey] ?: true }.stateIn(scope, SharingStarted.Eagerly, spotifyWasOn)

    /** Whether Spotify's own player gets its songs right now. */
    val spotifyPlays: StateFlow<Boolean> = combine(isSpotifyConnected, spotifyOn) { connected, on -> connected && on }
        .stateIn(scope, SharingStarted.Eagerly, isSpotifyConnected.value && spotifyWasOn)

    private val _statusChanges = MutableStateFlow(0)
    /** Goes up whenever an add-on starts or stops failing. */
    val statusChanges: StateFlow<Int> = _statusChanges.asStateFlow()

    private val addons = ConcurrentHashMap<String, AddonSource>()

    /** The sources to try for the next song, best first. */
    suspend fun enabled(): List<SourceConfig> = sourcesIn(store.data.first()).filter { it.enabled }

    fun addon(config: SourceConfig): AddonSource = addons.compute(config.id) { _, known ->
        known?.takeIf { it.config.baseUrl == config.baseUrl } ?: AddonSource(config) { _statusChanges.update { it + 1 } }
    }!!

    suspend fun setSpotifyOn(on: Boolean) {
        store.edit { it[SpotifySourceKey] = on }
    }

    /** YouTube stays on: it is what every other source falls back to. */
    suspend fun setEnabled(id: String, enabled: Boolean) {
        store.edit { prefs ->
            when (id) {
                YOUTUBE_SOURCE -> Unit
                JIOSAAVN_SOURCE -> prefs[EnableSaavnStreamingKey] = enabled
                else -> prefs[AddonSourcesKey] =
                    json.encodeToString(addonsIn(prefs).map { if (it.id == id) it.copy(enabled = enabled) else it })
            }
        }
    }

    /** Moves a source [by] places; -1 is one up. */
    suspend fun move(id: String, by: Int) {
        store.edit { prefs ->
            val ids = sourcesIn(prefs).map { it.id }.toMutableList()
            val from = ids.indexOf(id)
            if (from < 0) return@edit
            ids.removeAt(from)
            ids.add((from + by).coerceIn(0, ids.size), id)
            prefs[SourceOrderKey] = ids.joinToString(",")
        }
    }

    /** Adds an add-on, or updates the one with the same id. */
    suspend fun save(config: SourceConfig) {
        store.edit { prefs ->
            val known = addonsIn(prefs)
            val clean = config.copy(baseUrl = AddonClient.normalizeStoredUrl(config.baseUrl))
            prefs[AddonSourcesKey] = json.encodeToString(
                if (known.any { it.id == clean.id }) known.map { if (it.id == clean.id) clean else it } else listOf(clean) + known
            )
        }
    }

    suspend fun remove(id: String) {
        store.edit { prefs -> prefs[AddonSourcesKey] = json.encodeToString(addonsIn(prefs).filterNot { it.id == id }) }
        addons.remove(id)
    }

    /** Works out what kind of add-on answers at [url]; fails with a reason to show. */
    suspend fun identify(url: String, existing: SourceConfig?): Result<SourceConfig> =
        SourceFormats.identify(url).mapCatching { found ->
            when (found) {
                is DetectedFormat.Unsupported -> throw IllegalArgumentException(found.reason)
                is DetectedFormat.Addon -> (existing ?: SourceConfig()).copy(
                    baseUrl = found.baseUrl,
                    label = existing?.label.orEmpty().ifBlank { found.manifest.displayName },
                )
            }
        }

    suspend fun duplicateOf(config: SourceConfig): SourceConfig? = addonsIn(store.data.first())
        .firstOrNull { it.id != config.id && canonicalUrl(it.baseUrl) == canonicalUrl(config.baseUrl) }
}
