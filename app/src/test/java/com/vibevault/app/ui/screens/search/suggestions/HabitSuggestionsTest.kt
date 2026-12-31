package com.vibevault.app.ui.screens.search.suggestions

import com.vibevault.app.domain.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HabitSuggestionsTest {
    private fun song(title: String, artist: String) =
        Track(id = "$title/$artist", title = title, artist = artist, album = "", albumImageUrl = "", durationMs = 0)

    @Test fun `seeds take turns between most played and latest, one per artist`() {
        val seeds = suggestionSeeds(
            mostPlayed = listOf(song("A1", "A"), song("A2", "A"), song("B1", "B")),
            latest = listOf(song("C1", "C"), song("a3", "a, D"), song("X", "Unknown Artist")),
        )
        assertEquals(listOf("A1", "C1", "B1"), seeds.map { it.title })
        assertTrue(suggestionSeeds(emptyList(), emptyList()).isEmpty())
    }

    @Test fun `suggestions mix the seeds and leave out doubles, heard songs and too much of one artist`() {
        val picked = pickSuggestions(
            similar = listOf(
                listOf(song("One", "A"), song("Two", "A"), song("Three", "A"), song("Four", "A")),
                listOf(song("Heard", "B"), song("one", "a"), song("Five", "C")),
            ),
            heard = listOf(song("HEARD", "b")),
        )
        assertEquals(listOf("One", "Two", "Three", "Five"), picked.map { it.title })
    }
}
