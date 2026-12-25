package com.vibevault.app.data.lyrics

import com.vibevault.app.constants.ObsidianLyricsStyle
import com.vibevault.app.ui.screens.lyrics.DynamicLyricClock
import com.vibevault.app.ui.screens.lyrics.KineticLyricsPlanner
import com.vibevault.app.ui.screens.lyrics.KineticTokenRole
import com.vibevault.app.ui.screens.lyrics.TimelineLyricsPlanner
import com.vibevault.app.ui.screens.lyrics.TimelinePlaybackInterpolator
import com.vibevault.app.ui.screens.lyrics.TimelineStaircaseSpan
import com.vibevault.app.ui.screens.lyrics.enrichNeonWithInstrumentals
import com.vibevault.app.ui.screens.lyrics.isNeonInstrumentalLine
import com.vibevault.app.ui.screens.lyrics.sampleTimelineStaircaseY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianLyricsSystemTest {

    @Test
    fun anchorClock_scalesBySpeedAndFreezesWhenPaused() {
        var nowNanos = 1_000_000_000L
        val clock = AnchorClock { nowNanos }

        clock.reAnchor(positionMs = 10_000L, speed = 1.5f, playing = true)
        nowNanos += 400_000_000L // +400ms real time at 1.5x -> +600ms
        assertEquals(10_600L, clock.currentPosition())

        // Elapsed above 1000ms is clamped to protect against process sleep spikes
        nowNanos += 2_000_000_000L
        assertEquals(11_500L, clock.currentPosition())

        // Paused playback freezes cleanly at anchored position
        clock.reAnchor(positionMs = 12_000L, speed = 1.5f, playing = false)
        nowNanos += 500_000_000L
        assertEquals(12_000L, clock.currentPosition())
    }

    @Test
    fun lyricLineLookup_binarySearchesSortedAndUnsortedWithSkips() {
        data class Row(val timeMs: Long, val skip: Boolean = false)
        val rows = listOf(
            Row(5_000L),
            Row(1_000L),
            Row(3_000L, skip = true),
            Row(9_000L),
        )
        val lookup = LyricLineLookup(rows, startTimeMsOf = { it.timeMs }, isSkip = { it.skip })

        assertEquals(-1, lookup.activeIndexAt(500L))
        assertEquals(1, lookup.activeIndexAt(1_000L))
        assertEquals(1, lookup.activeIndexAt(3_500L)) // index 2 skipped
        assertEquals(0, lookup.activeIndexAt(5_000L))
        assertEquals(3, lookup.activeIndexAt(20_000L))
    }

    @Test
    fun dynamicLyricClock_advancesSmoothlyAndHandlesDiscontinuitySeek() {
        val clock = DynamicLyricClock(startMs = 0L)
        assertEquals(0L, clock.frame(nowMs = 1000.0, reportedMs = 0L, sampledAtMs = 1000.0, discontinuity = 0L))
        val advanced = clock.frame(nowMs = 1100.0, reportedMs = 100L, sampledAtMs = 1100.0, discontinuity = 0L)
        assertTrue("Expected smooth advance around 100ms, got $advanced", advanced in 80L..130L)

        // Seek discontinuity jump (>2000ms snaps directly)
        val sought = clock.frame(nowMs = 1200.0, reportedMs = 45_000L, sampledAtMs = 1200.0, discontinuity = 1L)
        assertEquals(45_000L, sought)

        clock.hold(positionMs = 45_500L, nowMs = 1250.0)
        assertEquals(45_500.0, clock.displayedMs, 0.01)
    }

    @Test
    fun sweptModels_convertWordTimestampsInSecondsAndSweepPartially() {
        val entries = listOf(
            LyricsEntry(
                time = 1000L,
                text = "Hello world",
                words = listOf(
                    WordTimestamp("Hello", 1.0, 2.0),
                    WordTimestamp("world", 2.0, 3.0)
                )
            ),
            LyricsEntry(time = 4000L, text = "Next line", words = null)
        )
        val obsidianLines = entries.toObsidianLyricLines(trackDurationMs = 10_000L)
        assertEquals(2, obsidianLines.size)
        assertEquals(1000L, obsidianLines[0].words[0].startTimeMs)
        assertEquals(2000L, obsidianLines[0].words[0].endTimeMs)
        assertEquals(3000L, obsidianLines[0].endTimeMs)

        val swept = obsidianLines.toSweptLyricLines()
        assertEquals(0f, swept[0].revealedChars(1000L), 0.01f)
        assertEquals(2.5f, swept[0].revealedChars(1500L), 0.05f)
        assertEquals("Hello world".length.toFloat(), swept[0].revealedChars(3100L), 0.01f)
    }

    @Test
    fun kineticLyricsPlanner_buildsBlocksTokenRolesAndInstrumentalGaps() {
        val lines = listOf(
            ObsidianLyricLine(startTimeMs = 5_000L, endTimeMs = 7_500L, text = "Dancing in the dark"),
            ObsidianLyricLine(startTimeMs = 13_000L, endTimeMs = 15_000L, text = "Underneath stars")
        )
        val blocks = KineticLyricsPlanner.buildBlocks(lines, maxCharsPerRow = 16, isSyncedTimeline = true)

        // Intro gap (0..5000) + line1 + mid gap (7500..13000) + line2
        assertEquals(4, blocks.size)
        assertTrue(blocks[0].isInstrumentalGap)
        assertFalse(blocks[1].isInstrumentalGap)
        assertTrue(blocks[2].isInstrumentalGap)
        assertFalse(blocks[3].isInstrumentalGap)

        val tokens = blocks[1].rows.flatMap { it.tokens }
        assertTrue(tokens.any { it.role == KineticTokenRole.CONNECTOR_ITALIC && it.displayText == "in" })
        assertTrue(tokens.any { it.role == KineticTokenRole.DISPLAY_BOXED })
    }

    @Test
    fun timelineLyricsPlanner_samplesWordProgressConnectorAndStaircaseY() {
        val lines = listOf(
            ObsidianLyricLine(
                startTimeMs = 5_000L,
                endTimeMs = 7_000L,
                text = "Two words",
                words = listOf(
                    ObsidianLyricWord("Two", 5_000L, 6_000L),
                    ObsidianLyricWord("words", 6_000L, 7_000L)
                )
            ),
            ObsidianLyricLine(
                startTimeMs = 8_000L,
                endTimeMs = 10_000L,
                text = "Here now"
            )
        )
        val phrases = TimelineLyricsPlanner.buildPhrases(lines, isSyncedTimeline = true)
        // Intro gap + phrase 1 + phrase 2
        assertEquals(3, phrases.size)
        assertTrue(phrases[0].isInstrumentalGap)

        val activeFirstWord = TimelinePlaybackInterpolator.sample(phrases, 5_500L)
        assertEquals(1, activeFirstWord.activePhraseIndex)
        assertEquals(0, activeFirstWord.activeWordIndex)
        assertEquals(0.5f, activeFirstWord.activeWordFraction, 0.05f)
        assertEquals(0f, activeFirstWord.connectorFraction, 0.01f)

        val connectorGlide = TimelinePlaybackInterpolator.sample(phrases, 7_500L)
        assertEquals(1, connectorGlide.activePhraseIndex)
        assertEquals(0.5f, connectorGlide.connectorFraction, 0.05f)

        val spans = listOf(
            TimelineStaircaseSpan(0f, 100f, 0f),
            TimelineStaircaseSpan(200f, 300f, -90f)
        )
        assertEquals(0f, sampleTimelineStaircaseY(spans, 50f), 0.01f)
        assertEquals(-45f, sampleTimelineStaircaseY(spans, 150f), 0.01f)
    }

    @Test
    fun lyricsProviderCoordinator_handlesFirstArrivalAutoUpgradeAndManualPin() {
        val lrclib = ObsidianLyricsSource.fromId("LrcLib")!!
        val better = ObsidianLyricsSource.fromId("BetterLyrics")!!
        val kugou = ObsidianLyricsSource.fromId("Kugou")!!

        val lineOnlyParser: (String) -> List<LyricsEntry> = { raw ->
            when (raw) {
                "PLAIN_SYNC" -> listOf(LyricsEntry(1000L, "Line one"), LyricsEntry(3000L, "Line two"))
                "WORD_SYNC" -> listOf(
                    LyricsEntry(1000L, "Word one", words = listOf(WordTimestamp("Word", 1.0, 1.5))),
                    LyricsEntry(3000L, "Word two", words = listOf(WordTimestamp("two", 3.0, 3.5)))
                )
                "KUGOU_LINE" -> listOf(LyricsEntry(1000L, "KuGou one"), LyricsEntry(3000L, "KuGou two"))
                else -> emptyList()
            }
        }

        val coordinator = LyricsProviderCoordinator(
            sources = listOf(lrclib, better, kugou),
            parser = lineOnlyParser
        )

        val startSnap = coordinator.markFetching("t1", listOf(lrclib, better, kugou))
        assertTrue(startSnap.isLoading)
        assertEquals(LyricsProviderState.FETCHING, startSnap.states[lrclib])

        // 1. Line-only LRCLIB arrives first -> published immediately
        val firstArrival = coordinator.recordFetchResult("t1", lrclib, "PLAIN_SYNC")
        assertEquals(lrclib, firstArrival.displaySource)
        assertFalse(firstArrival.isWordSynced)
        assertEquals("Line one", firstArrival.entries.first().text)

        // 2. BetterLyrics word-synced arrives next -> auto-upgrades because no manual pin
        val upgraded = coordinator.recordFetchResult("t1", better, "WORD_SYNC")
        assertEquals(better, upgraded.displaySource)
        assertTrue(upgraded.isWordSynced)

        // 3. KuGou returns empty -> marked NOT_FOUND
        val notFound = coordinator.recordFetchResult("t1", kugou, null)
        assertEquals(LyricsProviderState.NOT_FOUND, notFound.states[kugou])

        // 4. User manually pins LRCLIB -> switches instantly from cache and won't be overridden
        val cached = coordinator.pinSource("t1", lrclib)
        assertNotNull(cached)
        val pinnedSnap = coordinator.buildSnapshot("t1")
        assertEquals(lrclib, pinnedSnap.currentSource)
        assertEquals(lrclib, pinnedSnap.displaySource)

        // Manual pin to uncached source returns null until fetched
        assertNull(coordinator.pinSource("t1", kugou))
    }

    @Test
    fun obsidianLyricsStyle_mapsLegacyDynamicToAppleMusicAndSupportsObsidian() {
        assertEquals(ObsidianLyricsStyle.APPLE_MUSIC, ObsidianLyricsStyle.fromValue("DYNAMIC"))
        assertEquals(ObsidianLyricsStyle.APPLE_MUSIC, ObsidianLyricsStyle.fromValue("apple_music"))
        assertEquals(ObsidianLyricsStyle.OBSIDIAN, ObsidianLyricsStyle.fromValue("OBSIDIAN"))
        assertEquals(ObsidianLyricsStyle.KINETIC, ObsidianLyricsStyle.fromValue("KINETIC"))
        assertEquals(ObsidianLyricsStyle.TIMELINE, ObsidianLyricsStyle.fromValue("TIMELINE"))
        assertEquals("Apple Music", ObsidianLyricsStyle.APPLE_MUSIC.label)
        assertEquals("Obsidian", ObsidianLyricsStyle.OBSIDIAN.label)
    }

    @Test
    fun obsidianNeonLyrics_enrichesInstrumentalsAndIdentifiesGapMarkers() {
        assertTrue(isNeonInstrumentalLine(". . ."))
        assertTrue(isNeonInstrumentalLine("..."))
        assertTrue(isNeonInstrumentalLine("[Instrumental]"))
        assertTrue(isNeonInstrumentalLine("\u266A"))
        assertFalse(isNeonInstrumentalLine("Hello world"))

        val raw = listOf(
            ObsidianLyricLine(startTimeMs = 3_000L, endTimeMs = 5_000L, text = "First line"),
            ObsidianLyricLine(startTimeMs = 8_500L, endTimeMs = 10_000L, text = "Second line")
        )
        val enriched = raw.enrichNeonWithInstrumentals()
        // Intro gap (> 2200ms) + First line + Mid gap (8500 - 5000 = 3500 > 2500ms) + Second line
        assertEquals(4, enriched.size)
        assertEquals(". . .", enriched[0].text)
        assertEquals(0L, enriched[0].startTimeMs)
        assertEquals(3_000L, enriched[0].endTimeMs)
        assertEquals("First line", enriched[1].text)
        assertEquals(". . .", enriched[2].text)
        assertEquals(5_000L, enriched[2].startTimeMs)
        assertEquals(8_500L, enriched[2].endTimeMs)
        assertEquals("Second line", enriched[3].text)
    }
}
