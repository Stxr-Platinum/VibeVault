package com.vibevault.app.player.queue

import com.vibevault.app.domain.model.Track

/** A song's radio from Spotify alone; each page follows on from the last song of the one before. */
class SpotifyRadioQueue(
    override val preloadItem: Track,
    private val similarTo: suspend (Track) -> List<Track>,
) : Queue {
    private var seed: Track? = preloadItem
    private val served = mutableSetOf(preloadItem.id)

    override suspend fun getInitialStatus() =
        Queue.Status(title = null, items = listOf(preloadItem) + nextPage(), mediaItemIndex = 0)

    override fun hasNextPage(): Boolean = seed != null

    override suspend fun nextPage(): List<Track> {
        val from = seed ?: return emptyList()
        val fresh = similarTo(from).filter { served.add(it.id) }
        seed = fresh.lastOrNull()
        return fresh
    }
}
