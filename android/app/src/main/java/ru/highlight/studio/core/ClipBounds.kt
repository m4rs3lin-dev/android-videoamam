package ru.highlight.studio.core

data class Bounds(val startMs: Long, val endMs: Long) {
    val durationMs get() = endMs - startMs
}

object ClipBounds {
    const val MIN_MS = 3_000L
    const val MAX_MS = 180_000L
    private const val PAD = 150L

    /** Приводит границы к допустимым: внутри видео, не короче MIN и не длиннее MAX. */
    fun clamp(start: Long, end: Long, videoMs: Long, minMs: Long = MIN_MS, maxMs: Long = MAX_MS): Bounds {
        if (videoMs <= minMs) return Bounds(0, videoMs.coerceAtLeast(0))
        var s = start.coerceIn(0, videoMs)
        var e = end.coerceIn(0, videoMs)
        if (e < s) s = e.also { e = s }
        if (e - s < minMs) {
            e = (s + minMs).coerceAtMost(videoMs)
            s = (e - minMs).coerceAtLeast(0)
        }
        if (e - s > maxMs) e = s + maxMs
        return Bounds(s, e)
    }

    /** Не режет слова: если граница попала внутрь слова, расширяет клип до его начала/конца. */
    fun snapToWords(b: Bounds, words: List<Word>, videoMs: Long, maxMs: Long = MAX_MS): Bounds {
        var s = b.startMs
        var e = b.endMs
        words.firstOrNull { s > it.startMs && s < it.endMs }?.let { s = it.startMs - PAD }
        words.firstOrNull { e > it.startMs && e < it.endMs }?.let { e = it.endMs + PAD }
        return clamp(s, e, videoMs, maxMs = maxMs)
    }

    /**
     * Старается закончить клип после завершения реплики: идёт вперёд по словам,
     * пока не найдёт паузу >= pauseMs, но не дальше extendLimitMs.
     */
    fun extendToPause(b: Bounds, words: List<Word>, videoMs: Long, pauseMs: Long = 500, extendLimitMs: Long = 5_000): Bounds {
        var e = b.endMs
        for (w in words) {
            if (w.endMs <= b.endMs - 200) continue
            if (w.startMs - e > pauseMs) break
            if (w.endMs - b.endMs > extendLimitMs) break
            e = maxOf(e, w.endMs + PAD)
        }
        return clamp(b.startMs, e, videoMs)
    }

    /** Окно вокруг пика: 60% до события, 40% после (реакция и концовка). */
    fun aroundPeak(peakMs: Long, targetMs: Long, videoMs: Long): Bounds {
        var s = peakMs - targetMs * 6 / 10
        var e = s + targetMs
        if (s < 0) { e -= s; s = 0 }
        if (e > videoMs) { s -= e - videoMs; e = videoMs }
        return clamp(s, e, videoMs)
    }
}
