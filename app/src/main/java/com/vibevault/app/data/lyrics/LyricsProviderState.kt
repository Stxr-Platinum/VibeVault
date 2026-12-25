package com.vibevault.app.data.lyrics

enum class LyricsProviderState {
    NOT_FETCHED,
    FETCHING,
    FOUND,
    NOT_FOUND,
    UNAVAILABLE
}

data class ObsidianLyricsSource(
    val id: String,
    val label: String,
    val detail: String,
    val wordSynced: Boolean
) {
    companion object {
        val offered: List<ObsidianLyricsSource> = listOf(
            ObsidianLyricsSource(
                id = "Musixmatch",
                label = "Musixmatch",
                detail = "World's largest lyrics database with word & line sync",
                wordSynced = true
            ),
            ObsidianLyricsSource(
                id = "Unison",
                label = "Unison",
                detail = "Contributed syllable-synced community timings",
                wordSynced = true
            ),
            ObsidianLyricsSource(
                id = "YouLyPlus",
                label = "YouLyPlus",
                detail = "LyricsPlus multi-server syllable timings",
                wordSynced = true
            ),
            ObsidianLyricsSource(
                id = "Paxsenix",
                label = "PaxSenix",
                detail = "Syllable-level timings through keyless provider",
                wordSynced = true
            ),
            ObsidianLyricsSource(
                id = "BetterLyrics",
                label = "BetterLyrics",
                detail = "Apple-grade syllable timings, word by word",
                wordSynced = true
            ),
            ObsidianLyricsSource(
                id = "SimpMusic",
                label = "SimpMusic",
                detail = "Synced community lyrics catalog",
                wordSynced = false
            ),
            ObsidianLyricsSource(
                id = "LrcLib",
                label = "LRCLIB",
                detail = "Open synced LRC archive, whole lines",
                wordSynced = false
            ),
            ObsidianLyricsSource(
                id = "Kugou",
                label = "KuGou",
                detail = "Whole lines, strong Asian & global catalog",
                wordSynced = false
            ),
            ObsidianLyricsSource(
                id = "YouTubeSubtitle",
                label = "YouTube Captions",
                detail = "Timed captions matched to the playing video",
                wordSynced = false
            ),
            ObsidianLyricsSource(
                id = "YouTubeMusic",
                label = "YouTube Music",
                detail = "Plain lyrics from the track's Lyrics tab",
                wordSynced = false
            )
        )

        fun fromId(id: String?): ObsidianLyricsSource? =
            offered.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}
