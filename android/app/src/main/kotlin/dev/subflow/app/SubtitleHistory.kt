package dev.subflow.app

import java.util.ArrayDeque

/** One bounded history per translation session. IDs identify audio, so repeated speech can still append. */
internal class SubtitleHistory {
    data class Entry(val startMs: Long, val text: String)
    private val entries = ArrayDeque<Entry>()

    fun update(startMs: Long, text: String, limit: Int): Boolean {
        val replacement = Entry(startMs, text)
        val previous = entries.peekLast()
        if (text.isBlank() || previous == replacement || (previous != null && startMs < previous.startMs)) return false
        if (previous?.startMs == startMs) entries.removeLast()
        entries.addLast(replacement)
        trim(limit)
        return true
    }

    fun visible(limit: Int): List<Entry> {
        trim(limit)
        return entries.toList()
    }

    private fun trim(limit: Int) {
        val maximum = limit.coerceIn(1, 5)
        while (entries.size > maximum) entries.removeFirst()
    }

    fun clear() = entries.clear()
}

/** Allocates wrapped lines from newest to oldest while reserving one line per visible row. */
internal class SubtitleRowBudget(height: Int, lineHeight: Int, gap: Int, count: Int) {
    val rows = ((height + gap) / (lineHeight + gap)).coerceAtLeast(1).coerceAtMost(count)
    private var remaining = (height - (rows - 1).coerceAtLeast(0) * gap) / lineHeight

    fun limit(index: Int): Int = (remaining - index).coerceIn(1, if (index == rows - 1) 5 else 3)

    fun consume(measuredLines: Int) { remaining -= measuredLines }
}
