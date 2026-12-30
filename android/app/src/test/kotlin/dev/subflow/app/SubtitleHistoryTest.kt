package dev.subflow.app

import org.junit.Assert.*
import org.junit.Test

class SubtitleHistoryTest {
    @Test
    fun appendsInReadingOrderAndEvictsTheOldest() {
        val history = SubtitleHistory()
        for (entry in 1L..4L) {
            assertTrue(history.update(entry, "Sentence $entry", 3))
            assertEquals((maxOf(1L, entry - 2)..entry).toList(), history.visible(3).map { it.startMs })
        }
    }

    @Test
    fun allSupportedLimitsKeepOnlyTheNewestEntries() {
        for (limit in 1..5) {
            val history = SubtitleHistory()
            for (entry in 1L..8L) history.update(entry, "Sentence $entry", limit)
            assertEquals((9L - limit..8L).toList(), history.visible(limit).map { it.startMs })
            assertEquals(1, history.visible(1).size)
            assertEquals(1, history.visible(5).size)
        }
    }

    @Test
    fun aRevisionReplacesItsOwnRowAndDuplicateOutputLeavesOlderRowsIntact() {
        val history = SubtitleHistory()
        history.update(1, "The first sentence.", 3)
        history.update(2, "I went", 3)
        assertTrue(history.update(2, "I went to the gym.", 3))
        assertFalse(history.update(2, "I went to the gym.", 3))
        assertFalse(history.update(1, "A stale inference.", 3))
        assertEquals(listOf("The first sentence.", "I went to the gym."), history.visible(3).map { it.text })
    }

    @Test
    fun repeatedSpeechWithNewAudioAppendsAndSilenceDoesNotClearHistory() {
        val history = SubtitleHistory()
        history.update(1, "Really?", 3)
        history.update(2, "Really?", 3)
        assertFalse(history.update(300_000, "", 3))
        assertEquals(listOf("Really?", "Really?"), history.visible(3).map { it.text })
        history.clear()
        assertTrue(history.visible(3).isEmpty())
        assertTrue(history.update(1, "A new session.", 3))
    }

    @Test
    fun wrappedRowsRespectHeightAndGiveTheNewestSentenceMoreRoom() {
        val portrait = SubtitleRowBudget(height = 154, lineHeight = 20, gap = 4, count = 3)
        assertEquals(3, portrait.rows)
        assertEquals(5, portrait.limit(2))
        portrait.consume(4)
        assertEquals(2, portrait.limit(1))
        portrait.consume(2)
        assertEquals(1, portrait.limit(0))

        val landscapeLargeFont = SubtitleRowBudget(height = 90, lineHeight = 35, gap = 4, count = 5)
        assertEquals(2, landscapeLargeFont.rows)
        assertEquals(1, landscapeLargeFont.limit(1))
    }
}
