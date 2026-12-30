package dev.subflow.app

import org.junit.Assert.*
import org.junit.Test

class SpeechPipelineTest {
    private val frame = ShortArray(VAD_FRAME_SAMPLES) { 64 }
    private val digitalSilence = ShortArray(VAD_FRAME_SAMPLES)

    @Test
    fun portugueseKeepsClausePolarityAndPunctuatedRepetition() {
        assertEquals("a parte penal não exclui a parte tributária",
            portugueseForTranslation("a parte penal não não não não exclui a parte tributária"))
        assertEquals("O trem não partiu hoje.", portugueseForTranslation("O trem não não não partiu hoje."))
        for (clean in listOf("Não, não, não! Eu não disse isso.", "Ela não precisa dizer não.", "A casa não não mudou.")) {
            assertEquals(clean, portugueseForTranslation(clean))
        }
    }

    @Test
    fun silenceWaitsAndPauseFinalizesShortSpeech() {
        val result = mutableListOf<SpeechWindow>()
        val pipeline = SpeechWindower(onWindow = result::add)
        repeat(15) { pipeline.accept(frame, 0, it * FRAME_MS, 0f) }
        assertTrue(result.isEmpty())
        repeat(8) { pipeline.accept(frame, 0, (15 + it) * FRAME_MS, .9f) }
        repeat(12) { pipeline.accept(frame, 0, (23 + it) * FRAME_MS, 0f) }
        val window = result.single()
        assertTrue(window.final)
        assertEquals(256L, window.speechMs)
        assertEquals(15 * FRAME_MS, window.firstSpeechMs)
        assertEquals(23 * FRAME_MS, window.lastSpeechMs)
    }

    @Test
    fun longRunEmitsIncrementalWindowsWithBoundedOverlap() {
        val result = mutableListOf<SpeechWindow>()
        val pipeline = SpeechWindower(onWindow = result::add)
        repeat(210) { pipeline.accept(frame, 0, it * FRAME_MS, .9f) }
        repeat(12) { pipeline.accept(frame, 0, (210 + it) * FRAME_MS, 0f) }
        assertEquals(3, result.size)
        assertFalse(result.first().final)
        assertTrue(result.last().final)
        assertTrue(result.all { it.utterance == 1L })
        assertEquals(24 * FRAME_MS, result[1].overlapMs)
        assertEquals(210 * FRAME_MS, result.sumOf { it.speechMs })
        assertTrue(result.all { it.pcm.size <= 116 * VAD_FRAME_SAMPLES })
    }

    @Test
    fun queueOnlyEvictsWhenCapacityWouldBeExceededAndCountsSpeech() {
        val queue = SpeechQueue(capacity = 100)
        assertEquals(0, queue.offer(window(1, 0, 100, 0, samples = 50)).evicted)
        assertEquals(0, queue.offer(window(2, 100, 200, 0, samples = 50)).evicted)
        assertEquals(SpeechQueue.Offer(1, 80, 6), queue.offer(window(3, 200, 300, 0, samples = 50)))
        assertEquals(2L, queue.take()?.utterance)
        assertEquals(1 to 80L, queue.close())
        assertNull(queue.take())
    }

    @Test
    fun portugueseKeepsShortPausesInsideTheUtterance() {
        val result = mutableListOf<SpeechWindow>()
        val pipeline = SpeechWindower(longerPhrases = true, onWindow = result::add)
        repeat(80) { pipeline.accept(frame, 0, it * FRAME_MS, .9f) }
        repeat(19) { pipeline.accept(frame, 0, (80 + it) * FRAME_MS, 0f) }
        assertTrue(result.isEmpty())
        repeat(40) { pipeline.accept(frame, 0, (99 + it) * FRAME_MS, .9f) }
        repeat(20) { pipeline.accept(digitalSilence, 0, (139 + it) * FRAME_MS, 0f) }
        assertEquals(120 * FRAME_MS, result.single().speechMs)
        assertTrue(result.single().final)
    }

    @Test
    fun portugueseBoundsUnbrokenSpeechAndKeepsOneSecondOfContext() {
        val result = mutableListOf<SpeechWindow>()
        val pipeline = SpeechWindower(longerPhrases = true, onWindow = result::add)
        repeat(340) { pipeline.accept(frame, 0, it * FRAME_MS, .9f) }
        repeat(20) { pipeline.accept(digitalSilence, 0, (340 + it) * FRAME_MS, 0f) }
        assertEquals(2, result.size)
        assertEquals(248 * VAD_FRAME_SAMPLES, result.first().pcm.size)
        assertEquals(32 * FRAME_MS, result.last().overlapMs)
        assertEquals(340 * FRAME_MS, result.sumOf { it.speechMs })
    }

    @Test
    fun portugueseSkipsIsolatedTailBlipsButKeepsShortContinuations() {
        fun windows(tailFrames: Int): List<SpeechWindow> {
            val result = mutableListOf<SpeechWindow>()
            val pipeline = SpeechWindower(longerPhrases = true, onWindow = result::add)
            repeat(188) { pipeline.accept(frame, 0, it * FRAME_MS, .9f) }
            repeat(9) { pipeline.accept(frame, 0, (188 + it) * FRAME_MS, 0f) }
            assertTrue(result.isEmpty())
            pipeline.accept(frame, 0, 197 * FRAME_MS, 0f)
            assertFalse(result.single().final)
            repeat(tailFrames) { pipeline.accept(frame, 0, (198 + it) * FRAME_MS, .9f) }
            repeat(20) { pipeline.accept(digitalSilence, 0, (198 + tailFrames + it) * FRAME_MS, 0f) }
            return result
        }

        assertEquals(1, windows(1).size)
        val continuation = windows(3).last()
        assertTrue(continuation.final)
        assertEquals(96L, continuation.speechMs)
    }

    @Test
    fun portugueseRejectsBriefWeakActivityAndKeepsConfidentShortSpeech() {
        fun window(probability: Float): List<SpeechWindow> {
            val result = mutableListOf<SpeechWindow>()
            val pipeline = SpeechWindower(longerPhrases = true, onWindow = result::add)
            repeat(12) { pipeline.accept(frame, 0, it * FRAME_MS, probability) }
            repeat(20) { pipeline.accept(digitalSilence, 0, (12 + it) * FRAME_MS, 0f) }
            return result
        }
        assertTrue(window(.79f).isEmpty())
        val shortSpeech = window(.93f).single()
        assertEquals(32 * VAD_FRAME_SAMPLES, shortSpeech.pcm.size)
        assertEquals(32 * FRAME_MS, shortSpeech.openedMs)
    }

    @Test
    fun stabilizationUsesOverlapAndRetainsABriefLegitimateRepeat() {
        val cues = SubtitleStabilizer()
        assertEquals("I like this park.", cues.next(window(1, 0, 1000, 0), "I like this park.").text)
        val continued = cues.next(window(1, 800, 1800, 200), "this park. Let's go.")
        assertEquals("Let's go.", continued.text)
        assertEquals(2, continued.removedOverlap)
        assertEquals("Let's go. Let's go.", cues.next(window(2, 2600, 3500, 0), "Let's go. Let's go.").text)
        val loop = cues.next(window(3, 4000, 5000, 0), "Oh yes oh yes oh yes oh yes")
        val phrase = "speak of the light of the ministers"
        val observed = cues.next(window(4, 5100, 5900, 0), List(3) { phrase }.joinToString(" "))
        assertEquals("$phrase $phrase", observed.text)
        assertTrue(observed.removedLoop)
        assertTrue(loop.removedLoop)
        assertEquals("Oh yes oh yes", loop.text)
        assertNull(cues.next(window(4, 6000, 7000, 0), "[Music] [BLANK_AUDIO]").text)
    }

    @Test
    fun quickFinalTailKeepsTheInterimWordsVisible() {
        val cues = SubtitleStabilizer()
        val interim = window(1, 0, 3000, 0).copy(final = false)
        val tail = window(1, 2400, 3350, 600)
        cues.next(interim, "They went to visit the family", 3500)
        assertEquals("They went to visit the family on Sunday.",
            cues.next(tail, "the family on Sunday.", 3900).text)
        assertEquals("The next day.", cues.next(window(2, 3600, 4600, 0), "The next day.", 4650).text)
    }

    @Test
    fun unknownTokenizerMarkersDoNotReachTheOverlay() {
        val cues = SubtitleStabilizer()
        assertEquals("He said: Look.", cues.next(window(1, 0, 1000, 0), "He said:<unk>Look.").text)
        assertNull(cues.next(window(2, 1200, 2400, 0), "<unk>").text)
    }

    @Test
    fun provenLoopRemovesOnlyItsUnfinishedTail() {
        val phrase = "we were walking home"
        val repeats = List(3) { phrase }.joinToString(" ")
        fun result(tail: String) = SubtitleStabilizer().next(window(1, 0, 3000, 0), "$repeats $tail").text
        assertEquals("$phrase $phrase", result("we were"))
        assertEquals("$phrase $phrase we were tired.", result("we were tired."))
        assertEquals("$phrase $phrase we were.", result("we were."))
        assertEquals("$phrase $phrase we", result("we"))
    }

    private fun window(utterance: Long, start: Long, end: Long, overlap: Long, samples: Int = 512) =
        SpeechWindow(utterance, ShortArray(samples), start, start, end, end, overlap, 80, true)
}
