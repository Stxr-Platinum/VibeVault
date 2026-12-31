package com.vibevault.app.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.sources.SourceCapabilities
import com.vibevault.app.data.sources.SourceConfig
import com.vibevault.app.data.sources.SourceHealth
import com.vibevault.app.data.sources.SourceKind
import com.vibevault.app.data.sources.SourceRegistry
import com.vibevault.app.data.sources.addon.AddonClient
import com.vibevault.app.data.sources.addon.AddonSource
import com.vibevault.app.data.sources.addon.toHealth
import com.vibevault.app.player.media.StreamResolver
import com.vibevault.app.player.service.PlaybackService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** What a test of an add-on address found; [config] is null when nothing usable answered. */
class AddonVerdict(val config: SourceConfig?, val health: SourceHealth, val capabilities: SourceCapabilities? = null)

@androidx.annotation.OptIn(UnstableApi::class)
@HiltViewModel
class SourcesViewModel @Inject constructor(
    private val registry: SourceRegistry,
    private val streamResolver: StreamResolver,
    sessionManager: SessionManager,
) : ViewModel() {
    val sources: StateFlow<List<SourceConfig>> = registry.sources
    val spotifyOn: StateFlow<Boolean> = registry.spotifyOn
    val spotifyConnected: StateFlow<Boolean> = sessionManager.isSpotifyConnected

    private val checked = MutableStateFlow<Map<String, SourceHealth?>>(emptyMap())

    /** The state of every enabled add-on; null while it is being checked. A failure while playing shows at once. */
    val health: StateFlow<Map<String, SourceHealth?>> =
        combine(checked, registry.sources, registry.statusChanges) { checked, sources, _ ->
            sources.filter { it.kind == SourceKind.ADDON && it.enabled }
                .associate { it.id to (registry.addon(it).runtimeHealth() ?: checked[it.id]) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    fun checkAddons() {
        for (source in sources.value.filter { it.kind == SourceKind.ADDON && it.enabled }) {
            viewModelScope.launch {
                checked.update { it - source.id }
                val (health, found) = registry.addon(source).check(deep = false)
                checked.update { it + (source.id to health) }
                val saved = sources.value.firstOrNull { it.id == source.id } ?: return@launch
                if (health is SourceHealth.Ok && saved.with(found) != saved) registry.save(saved.with(found))
            }
        }
    }

    fun setSpotifyOn(on: Boolean) {
        viewModelScope.launch { registry.setSpotifyOn(on) }
    }

    fun setEnabled(source: SourceConfig, enabled: Boolean) {
        viewModelScope.launch {
            registry.setEnabled(source.id, enabled)
            applyToPlayback(gone = source.id.takeUnless { enabled })
        }
    }

    fun move(source: SourceConfig, by: Int) {
        viewModelScope.launch {
            registry.move(source.id, by)
            applyToPlayback()
        }
    }

    fun onQualityChanged() {
        viewModelScope.launch { applyToPlayback() }
    }

    /** Checks an address all the way to its audio, so that what gets saved is known to play. */
    suspend fun verify(url: String, existing: SourceConfig?): AddonVerdict {
        val config = registry.identify(url, existing).getOrElse {
            return AddonVerdict(null, AddonClient.describeError(it).toHealth())
        }
        registry.duplicateOf(config)?.let {
            return AddonVerdict(null, SourceHealth.Rejected("Already added as \"${it.displayName}\""))
        }
        val (health, found) = AddonSource(config).check(deep = true)
        return AddonVerdict(config.with(found), health, found)
    }

    fun save(config: SourceConfig, health: SourceHealth) {
        viewModelScope.launch {
            registry.save(config)
            checked.update { it + (config.id to health) }
            applyToPlayback(gone = config.id)
        }
    }

    fun delete(source: SourceConfig) {
        viewModelScope.launch {
            registry.remove(source.id)
            applyToPlayback(gone = source.id)
        }
    }

    /** The next song follows the new sources; one that [gone] is serving now changes over right away. */
    private suspend fun applyToPlayback(gone: String? = null) {
        val service = PlaybackService.instance
        streamResolver.forgetStreams(service?.player?.currentMediaItem?.mediaId)
        if (gone == null) return
        service?.leaveSource(gone)
        streamResolver.evictSource(gone)
    }

    private fun SourceConfig.with(found: SourceCapabilities) = copy(
        allowDownloads = found.downloads,
        supportsLossless = found.lossless,
        supportsHiRes = found.hiRes,
        supportsDolbyAtmos = found.dolbyAtmos,
    )
}
