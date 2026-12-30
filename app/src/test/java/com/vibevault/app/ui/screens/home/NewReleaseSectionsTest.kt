package com.vibevault.app.ui.screens.home

import com.music.spotify.Spotify
import org.junit.Assert.assertEquals
import org.junit.Test

class NewReleaseSectionsTest {

    private val album = Spotify.HomeCard.Album("1", "spotify:album:1", "Album", "", "Artist", "Artist")
    private val show = Spotify.HomeCard.Show("2", "spotify:show:2", "Show", "", "Host", isEpisode = false)

    private fun section(title: String, vararg items: Spotify.HomeCard) = Spotify.HomeSection("uri", title, items.toList())

    @Test
    fun `keeps only the shelves that announce new music`() {
        val found = newReleaseSections(
            listOf(
                section("New releases for you", album),
                section("What's new", album),
                section("Popular new release", album),
                section("Jump back in", album),
                section("Newcastle favourites", album),
                section("", album),
            )
        )
        assertEquals(listOf("New releases for you", "What's new", "Popular new release"), found.map { it.title })
    }

    @Test
    fun `drops podcasts and the shelves left empty without them`() {
        val found = newReleaseSections(listOf(section("New episodes", show), section("New for you", show, album)))
        assertEquals(listOf(section("New for you", album)), found)
    }
}
