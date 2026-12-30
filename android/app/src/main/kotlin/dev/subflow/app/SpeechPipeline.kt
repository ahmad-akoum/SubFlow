package dev.subflow.app

import java.util.ArrayDeque
import java.util.Locale

internal const val SAMPLE_RATE = 16_000
internal const val VAD_FRAME_SAMPLES = 512
internal const val FRAME_MS = 32L
private const val MIN_SPEECH_FRAMES = 3

internal data class SpeechWindow(
    val utterance: Long,
    val pcm: ShortArray,
    val startMs: Long,
    val firstSpeechMs: Long,
    val lastSpeechMs: Long,
    val openedMs: Long,
    val overlapMs: Long,
    val speechMs: Long,
    val final: Boolean,
)

internal class SpeechWindower(
    private val longerPhrases: Boolean = false,
    private val onWindow: (SpeechWindow) -> Unit,
) {
    private data class Frame(val pcm: ShortArray, val startMs: Long, val speech: Boolean, val probability: Float)
    private val frames = ArrayDeque<Frame>()
    private var utterance = 0L
    private var active = false
    private var consecutive = 0
    private var silence = 0
    private var overlap = 0
    private val preRoll = if (longerPhrases) 12 else 9
    private val finishAfter = if (longerPhrases) 20 else 12

    fun accept(pcm: ShortArray, offset: Int, startMs: Long, probability: Float) {
        val speech = probability >= if (active) 0.32f else 0.49f
        val samples = pcm.copyOfRange(offset, offset + VAD_FRAME_SAMPLES)
        frames.addLast(Frame(samples, startMs, speech, probability))
        if (!active) {
            while (frames.size > preRoll) frames.removeFirst()
            consecutive = if (speech) consecutive + 1 else 0
            if (consecutive < MIN_SPEECH_FRAMES) return
            active = true
            utterance++
            silence = 0
        }
        silence = if (speech) 0 else silence + 1
        val split = if (longerPhrases) frames.size >= 248 ||
            (frames.size - overlap >= 188 && silence >= 10) else frames.size - overlap >= 92
        if (silence >= finishAfter) {
            emit(final = true)
            clearUtterance()
        } else if (split) {
            emit(final = false)
            val retain = if (longerPhrases) 32 else 24
            while (frames.size > retain) frames.removeFirst()
            overlap = frames.size
        }
    }

    private fun emit(final: Boolean) {
        val newFrames = frames.drop(overlap)
        val fresh = newFrames.filter { it.speech }
        if (fresh.isEmpty()) return
        // A final VAD blip shorter than the onset gate would mostly retranslate the overlap.
        if (longerPhrases && final && overlap > 0 && fresh.size < MIN_SPEECH_FRAMES) return
        if (longerPhrases && fresh.size < 15 && newFrames.none { it.probability >= .85f }) return
        val buffer = ShortArray(frames.size * VAD_FRAME_SAMPLES)
        frames.forEachIndexed { i, frame -> frame.pcm.copyInto(buffer, i * VAD_FRAME_SAMPLES) }
        onWindow(SpeechWindow(
            utterance, buffer, frames.first.startMs, fresh.first().startMs, fresh.last().startMs + FRAME_MS,
            frames.last.startMs + FRAME_MS, overlap * FRAME_MS, fresh.size * FRAME_MS, final,
        ))
    }

    private fun clearUtterance() {
        active = false
        consecutive = 0
        silence = 0
        overlap = 0
        while (frames.size > preRoll) frames.removeFirst()
    }
}

internal class SpeechQueue(private val capacity: Int = 12 * SAMPLE_RATE) {
    data class Offer(val evicted: Int, val evictedSpeechMs: Long, val bufferedMs: Long)
    private val lock = Object()
    private val windows = ArrayDeque<SpeechWindow>()
    private var pending = 0
    private var closed = false

    fun offer(window: SpeechWindow): Offer = synchronized(lock) {
        if (closed) return Offer(0, 0, 0)
        var count = 0
        var lostSpeech = 0L
        while (windows.isNotEmpty() && pending + window.pcm.size > capacity) {
            val expired = windows.removeFirst()
            pending -= expired.pcm.size
            lostSpeech += expired.speechMs
            count++
        }
        if (window.pcm.size > capacity) return Offer(count + 1, lostSpeech + window.speechMs, 0)
        windows.addLast(window)
        pending += window.pcm.size
        lock.notifyAll()
        Offer(count, lostSpeech, pending * 1000L / SAMPLE_RATE)
    }

    fun take(): SpeechWindow? = synchronized(lock) {
        while (windows.isEmpty() && !closed) lock.wait()
        windows.pollFirst()?.also { pending -= it.pcm.size }
    }

    fun close(): Pair<Int, Long> = synchronized(lock) {
        val remaining = windows.size to windows.sumOf { it.speechMs }
        closed = true
        windows.clear()
        pending = 0
        lock.notifyAll()
        remaining
    }
}

internal class SubtitleStabilizer {
    data class Cue(val text: String?, val removedOverlap: Int = 0, val removedLoop: Boolean = false, val startMs: Long? = null)
    private val markers = Regex("""<unk>|\[(?i:music|blank_audio|silence|applause|laughter|noise|inaudible|speaking[^\]]*)\]|\((?i:music|silence|applause|laughter|noise|inaudible)\)""")
    private val whitespace = Regex("\\s+")
    private val punctuation = Regex("[^\\p{L}\\p{N}]")
    private var previousUtterance = -1L
    private var previousEnd = 0L
    private var previousWords = emptyList<String>()

    private var previousCaption = ""
    private var previousDisplayMs = 0L
    private var previousWasInterim = false
    private var previousCaptionStart = 0L

    fun next(window: SpeechWindow, text: String, nowMs: Long = window.openedMs): Cue {
        val words = text.replace(markers, " ").trim().split(whitespace).filter { normalize(it).isNotEmpty() }
        if (words.isEmpty() || words.none { it.any(Char::isLetter) }) return Cue(null)
        val keys = words.map(::normalize)
        val sameAudio = window.utterance == previousUtterance && window.startMs < previousEnd && window.overlapMs > 0
        val trim = if (sameAudio) {
            (minOf(keys.size, previousWords.size) downTo 2)
                .firstOrNull { previousWords.takeLast(it) == keys.take(it) } ?: 0
        } else 0

        val accepted = mutableListOf<String>()
        val acceptedKeys = mutableListOf<String>()
        var loop = false
        var i = trim
        while (i < words.size) {
            val width = (2..((keys.size - i) / 3)).firstOrNull { width ->
                i + width * 3 <= keys.size &&
                    keys.subList(i, i + width) == keys.subList(i + width, i + width * 2) &&
                    keys.subList(i, i + width) == keys.subList(i + width * 2, i + width * 3)
            }
            if (width == null) {
                accepted.add(words[i])
                acceptedKeys.add(keys[i])
                i++
            } else {
                val phrase = keys.subList(i, i + width)
                accepted.addAll(words.subList(i, i + width * 2))
                acceptedKeys.addAll(keys.subList(i, i + width * 2))
                i += width * 3
                while (i + width <= keys.size && keys.subList(i, i + width) == phrase) i += width
                // A decoder can hit its token limit partway through another copy.
                val tail = keys.size - i
                if (tail in 2 until width && keys.subList(i, keys.size) == phrase.take(tail) &&
                    words.last().last().isLetterOrDigit()) {
                    i = keys.size
                }
                loop = true
            }
        }
        previousUtterance = window.utterance
        previousEnd = window.openedMs
        previousWords = (if (sameAudio) previousWords + acceptedKeys else acceptedKeys).takeLast(8)
        val addition = accepted.joinToString(" ").ifEmpty { return Cue(null, trim, loop) }
        // A short final tail can finish almost immediately after its interim cue.
        // Keep those just-shown words on screen while the reader finishes them.
        val retain = sameAudio && previousWasInterim && window.final &&
            nowMs - previousDisplayMs in 0..900 && previousCaption.length + addition.length < 160
        val caption = if (retain) "$previousCaption $addition" else addition
        if (!retain) previousCaptionStart = window.startMs
        previousCaption = caption
        previousDisplayMs = nowMs
        previousWasInterim = !window.final
        return Cue(caption, trim, loop, previousCaptionStart)
    }

    private fun normalize(value: String): String = value.lowercase(Locale.ROOT).replace(punctuation, "")
}
