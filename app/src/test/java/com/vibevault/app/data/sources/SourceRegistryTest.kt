package com.vibevault.app.data.sources

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import com.vibevault.app.constants.EnableSaavnStreamingKey
import com.vibevault.app.constants.SpotifySourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SourceRegistryTest {
    @get:Rule val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connected = MutableStateFlow(true)
    private val store by lazy {
        PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "test.preferences_pb") }
    }
    private val registry by lazy { SourceRegistry(store, connected, spotifyWasOn = true, scope) }

    private fun addon(id: String) = SourceConfig(id = id, label = id, baseUrl = "https://$id.example")
    private suspend fun ids() = registry.enabled().map { it.id }

    @After fun stop() = scope.cancel()

    @Test
    fun `JioSaavn comes before YouTube until the user says otherwise`() = runBlocking {
        assertEquals(listOf(JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
        registry.move(YOUTUBE_SOURCE, -1)
        assertEquals(listOf(YOUTUBE_SOURCE, JIOSAAVN_SOURCE), ids())
        registry.move(YOUTUBE_SOURCE, -1)
        assertEquals(listOf(YOUTUBE_SOURCE, JIOSAAVN_SOURCE), ids())
    }

    @Test
    fun `a switched off source is not tried and keeps its place`() = runBlocking {
        registry.setEnabled(JIOSAAVN_SOURCE, false)
        assertEquals(listOf(YOUTUBE_SOURCE), ids())
        assertEquals(false, store.data.first()[EnableSaavnStreamingKey])
        registry.setEnabled(JIOSAAVN_SOURCE, true)
        assertEquals(listOf(JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
    }

    @Test
    fun `YouTube can not be switched off`() = runBlocking {
        registry.setEnabled(YOUTUBE_SOURCE, false)
        assertTrue(YOUTUBE_SOURCE in ids())
    }

    @Test
    fun `a new add-on goes first, whatever was reordered before`() = runBlocking {
        registry.save(addon("a"))
        assertEquals(listOf("a", JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
        registry.move("a", 2)
        registry.save(addon("b"))
        assertEquals(listOf("b", JIOSAAVN_SOURCE, YOUTUBE_SOURCE, "a"), ids())
        registry.save(addon("a").copy(enabled = false))
        assertEquals(listOf("b", JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
        registry.remove("b")
        assertEquals(listOf(JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
    }

    @Test
    fun `the same server is recognised however its address is typed`() = runBlocking {
        registry.save(addon("a"))
        assertEquals("a", registry.duplicateOf(addon("x").copy(baseUrl = "https://A.example/manifest.json"))?.id)
        assertNull(registry.duplicateOf(addon("a")))
        assertNull(registry.duplicateOf(addon("b")))
    }

    @Test
    fun `Spotify plays only while it is connected and switched on`() = runBlocking {
        suspend fun plays(expected: Boolean) = withTimeout(5_000) { registry.spotifyPlays.first { it == expected } }
        plays(true)
        registry.setSpotifyOn(false)
        plays(false)
        assertEquals(false, store.data.first()[SpotifySourceKey])
        registry.setSpotifyOn(true)
        plays(true)
        connected.value = false
        plays(false)
        assertFalse(registry.spotifyPlays.value)
    }

    @Test
    fun `unreadable add-ons leave the built-in sources working`() = runBlocking {
        store.edit { it[com.vibevault.app.constants.AddonSourcesKey] = "not json" }
        assertEquals(listOf(JIOSAAVN_SOURCE, YOUTUBE_SOURCE), ids())
    }

    @Test fun `song details name the source the audio came from`() {
        val sources = listOf(SourceConfig(id = "a", label = "My Server"))
        assertEquals("stream", sources.playbackLabel(JIOSAAVN_SOURCE))
        assertEquals("YouTube", sources.playbackLabel(YOUTUBE_SOURCE))
        assertEquals("My Server", sources.playbackLabel("a"))
        assertEquals(null, sources.playbackLabel("gone"))
    }
}
