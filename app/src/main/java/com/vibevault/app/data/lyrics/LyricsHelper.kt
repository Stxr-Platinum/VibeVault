package com.vibevault.app.data.lyrics

import android.content.Context
import android.util.Log
import android.util.LruCache
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class CachedProviderLyrics(
    val source: ObsidianLyricsSource,
    val rawLyrics: String,
    val entries: List<LyricsEntry>,
    val isSynced: Boolean,
    val isWordSynced: Boolean,
)

data class LyricsProviderSnapshot(
    val trackId: String,
    val states: Map<ObsidianLyricsSource, LyricsProviderState>,
    val currentSource: ObsidianLyricsSource?,
    val displaySource: ObsidianLyricsSource?,
    val entries: List<LyricsEntry>,
    val rawLyrics: String,
    val isLoading: Boolean,
    val syncedLyrics: Boolean,
    val isWordSynced: Boolean,
)

/**
 * Pure Kotlin coordinator for Obsidian-style multi-provider lyrics state, track-isolated caching,
 * first-arrival progressive display, auto-upgrade to word-synced, and manual pinning.
 */
class LyricsProviderCoordinator(
    private val sources: List<ObsidianLyricsSource> = ObsidianLyricsSource.offered,
    private val parser: (String) -> List<LyricsEntry> = { LyricsUtils.parseLyrics(it) },
) {
    private val cache = ConcurrentHashMap<String, ConcurrentHashMap<ObsidianLyricsSource, CachedProviderLyrics>>()
    private val statesByTrack = ConcurrentHashMap<String, ConcurrentHashMap<ObsidianLyricsSource, LyricsProviderState>>()
    private val selectedByTrack = ConcurrentHashMap<String, ObsidianLyricsSource>()
    private val displayedByTrack = ConcurrentHashMap<String, ObsidianLyricsSource>()

    fun initialStates(trackId: String): Map<ObsidianLyricsSource, LyricsProviderState> {
        val map = statesByTrack.getOrPut(trackId) {
            ConcurrentHashMap<ObsidianLyricsSource, LyricsProviderState>().apply {
                sources.forEach { put(it, LyricsProviderState.NOT_FETCHED) }
            }
        }
        return map.toMap()
    }

    fun markFetching(trackId: String, targets: Collection<ObsidianLyricsSource>): LyricsProviderSnapshot {
        val stateMap = statesByTrack.getOrPut(trackId) {
            ConcurrentHashMap<ObsidianLyricsSource, LyricsProviderState>().apply {
                sources.forEach { put(it, LyricsProviderState.NOT_FETCHED) }
            }
        }
        targets.forEach { stateMap[it] = LyricsProviderState.FETCHING }
        return buildSnapshot(trackId)
    }

    fun resetTrack(trackId: String) {
        cache.remove(trackId)
        statesByTrack.remove(trackId)
        selectedByTrack.remove(trackId)
        displayedByTrack.remove(trackId)
    }

    fun pinSource(trackId: String, source: ObsidianLyricsSource): CachedProviderLyrics? {
        selectedByTrack[trackId] = source
        val cached = cache[trackId]?.get(source)
        if (cached != null) {
            displayedByTrack[trackId] = source
        }
        return cached
    }

    fun markUnavailable(trackId: String, source: ObsidianLyricsSource): LyricsProviderSnapshot {
        val stateMap = statesByTrack.getOrPut(trackId) { ConcurrentHashMap() }
        stateMap[source] = LyricsProviderState.UNAVAILABLE
        return buildSnapshot(trackId)
    }

    fun recordFetchResult(
        trackId: String,
        source: ObsidianLyricsSource,
        rawLyrics: String?,
        hadError: Boolean = false,
    ): LyricsProviderSnapshot {
        val stateMap = statesByTrack.getOrPut(trackId) { ConcurrentHashMap() }
        val clean = rawLyrics?.takeIf { it.isNotBlank() && it != LyricsHelper.LYRICS_NOT_FOUND }
        if (clean == null) {
            stateMap[source] = if (hadError) LyricsProviderState.UNAVAILABLE else LyricsProviderState.NOT_FOUND
            return buildSnapshot(trackId)
        }

        val entries = parser(clean)
        if (entries.isEmpty()) {
            stateMap[source] = LyricsProviderState.NOT_FOUND
            return buildSnapshot(trackId)
        }

        val synced = entries.hasSyncedTimestamps()
        val wordSynced = entries.any { !it.words.isNullOrEmpty() }
        val cachedEntry = CachedProviderLyrics(
            source = source,
            rawLyrics = clean,
            entries = entries,
            isSynced = synced,
            isWordSynced = wordSynced,
        )
        val trackCache = cache.getOrPut(trackId) { ConcurrentHashMap() }
        trackCache[source] = cachedEntry
        stateMap[source] = LyricsProviderState.FOUND

        val manual = selectedByTrack[trackId]
        val currentDisplay = displayedByTrack[trackId]
        val existingDisplay = currentDisplay?.let { trackCache[it] }

        when {
            // If user explicitly pinned this source, display it immediately.
            manual == source -> {
                displayedByTrack[trackId] = source
            }
            // If user has NOT manually pinned a source, show first arrival immediately
            // and upgrade automatically only if incoming quality is strictly better.
            manual == null && existingDisplay == null -> {
                displayedByTrack[trackId] = source
            }
            manual == null && existingDisplay != null -> {
                val shouldUpgrade = (!existingDisplay.isWordSynced && cachedEntry.isWordSynced) ||
                    (!existingDisplay.isSynced && cachedEntry.isSynced)
                if (shouldUpgrade) {
                    displayedByTrack[trackId] = source
                }
            }
        }
        return buildSnapshot(trackId)
    }

    fun getCached(trackId: String, source: ObsidianLyricsSource): CachedProviderLyrics? =
        cache[trackId]?.get(source)

    fun buildSnapshot(trackId: String): LyricsProviderSnapshot {
        val stateMap = initialStates(trackId)
        val manual = selectedByTrack[trackId]
        val displaySource = displayedByTrack[trackId]
        val activeCached = displaySource?.let { cache[trackId]?.get(it) }
            ?: manual?.let { cache[trackId]?.get(it) }
        val stillLoading = stateMap.values.any { it == LyricsProviderState.FETCHING }
        return LyricsProviderSnapshot(
            trackId = trackId,
            states = stateMap,
            currentSource = manual,
            displaySource = activeCached?.source ?: displaySource,
            entries = activeCached?.entries ?: emptyList(),
            rawLyrics = activeCached?.rawLyrics ?: "",
            isLoading = stillLoading && activeCached == null,
            syncedLyrics = activeCached?.isSynced ?: false,
            isWordSynced = activeCached?.isWordSynced ?: false,
        )
    }
}

@Singleton
class LyricsHelper @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    companion object {
        private const val TAG = "LyricsHelper"
        private const val MAX_CACHE_SIZE = 50
        private const val PROVIDER_TIMEOUT_MS = 12_000L
        const val LYRICS_NOT_FOUND = ""
    }

    private val cache = LruCache<String, List<LyricsResult>>(MAX_CACHE_SIZE)
    private var currentLyricsJob: Job? = null
    private val helperScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeFetches = mutableMapOf<String, Deferred<LyricsWithProvider>>()
    private val fetchesMutex = Mutex()
    private val coordinator = LyricsProviderCoordinator()
    private val snapshotMutex = Mutex()

    private fun getMetadataCacheKey(title: String, artist: String): String =
        "$artist-$title".replace(" ", "").lowercase()

    fun getCurrentSnapshot(trackId: String): LyricsProviderSnapshot =
        coordinator.buildSnapshot(trackId)

    suspend fun fetchTrackLyricsProgressive(
        trackId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        forceRefresh: Boolean = false,
        onSnapshot: suspend (LyricsProviderSnapshot) -> Unit,
    ) {
        if (forceRefresh) {
            coordinator.resetTrack(trackId)
        } else {
            val existing = coordinator.buildSnapshot(trackId)
            if (existing.entries.isNotEmpty() || existing.states.values.any { it == LyricsProviderState.FOUND }) {
                onSnapshot(existing)
                return
            }
        }

        val orderedProviders = LyricsProviderRegistry.getOrderedProviders()
        val enabledPairs = orderedProviders.mapNotNull { provider ->
            val src = ObsidianLyricsSource.fromId(provider.name) ?: return@mapNotNull null
            if (provider.isEnabled(context)) src to provider else null
        }
        val disabledSources = orderedProviders.mapNotNull { provider ->
            val src = ObsidianLyricsSource.fromId(provider.name) ?: return@mapNotNull null
            if (!provider.isEnabled(context)) src else null
        }

        snapshotMutex.withLock {
            disabledSources.forEach { coordinator.markUnavailable(trackId, it) }
            val startSnap = coordinator.markFetching(trackId, enabledPairs.map { it.first })
            onSnapshot(startSnap)
        }

        coroutineScope {
            enabledPairs.forEach { (source, provider) ->
                launch {
                    var fetchedText: String? = null
                    var hadError = false
                    try {
                        val result = withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                            provider.getLyrics(trackId, title, artist, duration, album)
                        }
                        if (result == null) {
                            hadError = true
                        } else {
                            result.onSuccess { text ->
                                fetchedText = text
                            }.onFailure {
                                hadError = true
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        hadError = true
                        Log.w(TAG, "Provider ${provider.name} threw for '$title'", e)
                    }

                    val updated = snapshotMutex.withLock {
                        coordinator.recordFetchResult(
                            trackId = trackId,
                            source = source,
                            rawLyrics = fetchedText,
                            hadError = hadError
                        )
                    }
                    onSnapshot(updated)
                }
            }
        }
    }

    suspend fun selectProvider(
        trackId: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
        source: ObsidianLyricsSource,
        onSnapshot: suspend (LyricsProviderSnapshot) -> Unit,
    ) {
        val cached = snapshotMutex.withLock {
            coordinator.pinSource(trackId, source)
        }
        if (cached != null) {
            onSnapshot(coordinator.buildSnapshot(trackId))
            return
        }

        val provider = LyricsProviderRegistry.getProviderByName(source.id)
        if (provider == null || !provider.isEnabled(context)) {
            val unavailable = snapshotMutex.withLock {
                coordinator.markUnavailable(trackId, source)
            }
            onSnapshot(unavailable)
            return
        }

        val fetching = snapshotMutex.withLock {
            coordinator.markFetching(trackId, listOf(source))
        }
        onSnapshot(fetching)

        var fetchedText: String? = null
        var hadError = false
        try {
            val result = withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                provider.getLyrics(trackId, title, artist, duration, album)
            }
            if (result == null) {
                hadError = true
            } else {
                result.onSuccess { fetchedText = it }.onFailure { hadError = true }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            hadError = true
            Log.w(TAG, "Manual fetch from ${provider.name} failed for '$title'", e)
        }

        val updated = snapshotMutex.withLock {
            coordinator.recordFetchResult(
                trackId = trackId,
                source = source,
                rawLyrics = fetchedText,
                hadError = hadError
            )
        }
        onSnapshot(updated)
    }

    suspend fun getLyrics(
        id: String,
        title: String,
        artist: String,
        duration: Int,
        album: String? = null,
    ): LyricsWithProvider {
        currentLyricsJob?.cancel()

        val metaKey = getMetadataCacheKey(title, artist)
        val cachedById = cache.get(id)?.firstOrNull()
        if (cachedById != null && cachedById.lyrics.isNotBlank() && cachedById.lyrics != LYRICS_NOT_FOUND) {
            return LyricsWithProvider(cachedById.lyrics, cachedById.providerName)
        }

        val cachedByMeta = cache.get(metaKey)?.firstOrNull()
        if (cachedByMeta != null && cachedByMeta.lyrics.isNotBlank() && cachedByMeta.lyrics != LYRICS_NOT_FOUND) {
            return LyricsWithProvider(cachedByMeta.lyrics, cachedByMeta.providerName)
        }

        val deferred = fetchesMutex.withLock {
            activeFetches.getOrPut(id) {
                helperScope.async {
                    val providers = LyricsProviderRegistry.getOrderedProviders()
                    for (provider in providers) {
                        if (provider.isEnabled(context)) {
                            try {
                                val result = provider.getLyrics(id, title, artist, duration, album)
                                val lyrics = result.getOrNull()
                                if (!lyrics.isNullOrBlank() && lyrics != LYRICS_NOT_FOUND) {
                                    val resultObj = LyricsResult(provider.name, lyrics)
                                    cache.put(id, listOf(resultObj))
                                    cache.put(metaKey, listOf(resultObj))
                                    return@async LyricsWithProvider(lyrics, provider.name)
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Provider ${provider.name} threw exception for '$title'", e)
                            }
                        }
                    }
                    LyricsWithProvider(LYRICS_NOT_FOUND, "Unknown")
                }
            }
        }

        return try {
            deferred.await()
        } finally {
            fetchesMutex.withLock {
                activeFetches.remove(id)
            }
        }
    }

    suspend fun getAllLyrics(
        mediaId: String,
        songTitle: String,
        songArtists: String,
        duration: Int,
        album: String? = null,
        callback: (LyricsResult) -> Unit,
    ) {
        currentLyricsJob?.cancel()

        val cacheKey = getMetadataCacheKey(songTitle, songArtists)
        cache.get(cacheKey)?.let { results ->
            results.forEach { callback(it) }
            return
        }

        val allResult = mutableListOf<LyricsResult>()
        val providers = LyricsProviderRegistry.getOrderedProviders()
        currentLyricsJob = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            providers.forEach { provider ->
                if (provider.isEnabled(context)) {
                    try {
                        provider.getAllLyrics(mediaId, songTitle, songArtists, duration, album) { lyrics ->
                            if (lyrics.isNotBlank() && lyrics != LYRICS_NOT_FOUND) {
                                val result = LyricsResult(provider.name, lyrics)
                                allResult += result
                                callback(result)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Provider ${provider.name} threw exception in getAllLyrics", e)
                    }
                }
            }
            if (allResult.isNotEmpty()) {
                cache.put(cacheKey, allResult)
                if (mediaId.isNotBlank()) {
                    cache.put(mediaId, allResult)
                }
            }
        }

        currentLyricsJob?.join()
    }

    fun cancelCurrentLyricsJob() {
        currentLyricsJob?.cancel()
        currentLyricsJob = null
    }
}

data class LyricsResult(
    val providerName: String,
    val lyrics: String,
)

data class LyricsWithProvider(
    val lyrics: String,
    val provider: String,
)
