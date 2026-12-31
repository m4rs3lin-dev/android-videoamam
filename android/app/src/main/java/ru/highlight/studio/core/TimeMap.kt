package ru.highlight.studio.core

/** Отрезки исходника, попадающие в ролик, и перевод времени «исходник ↔ результат». */
class TimeMap(val segments: List<Bounds>) {
    val outputMs: Long = segments.sumOf { it.durationMs }

    fun offsetOf(index: Int): Long = segments.take(index).sumOf { it.durationMs }

    /** null, если момент вырезан. */
    fun toOutput(sourceMs: Long): Long? {
        var acc = 0L
        for (s in segments) {
            if (sourceMs >= s.startMs && sourceMs <= s.endMs) return acc + sourceMs - s.startMs
            acc += s.durationMs
        }
        return null
    }

    fun toSource(outputMs: Long): Long {
        var acc = 0L
        for (s in segments) {
            if (outputMs < acc + s.durationMs) return s.startMs + (outputMs - acc)
            acc += s.durationMs
        }
        return segments.lastOrNull()?.endMs ?: 0
    }

    fun mapRange(start: Long, end: Long): LongRange? {
        var from = -1L
        var to = -1L
        var acc = 0L
        for (s in segments) {
            val a = maxOf(start, s.startMs)
            val b = minOf(end, s.endMs)
            if (b > a) {
                if (from < 0) from = acc + a - s.startMs
                to = acc + b - s.startMs
            }
            acc += s.durationMs
        }
        return if (from >= 0 && to > from) from..to else null
    }

    companion object {
        /**
         * Вырезает тишину длиннее minSilenceMs. levelsDb — уровни окнами windowMs, начиная с clip.startMs.
         * Сохраняет отступы keepMs вокруг звука и не режет внутри слов.
         */
        fun withoutSilence(
            clip: Bounds, levelsDb: List<Float>, windowMs: Long, words: List<Word>,
            minSilenceMs: Long, thresholdDb: Float = -42f, keepMs: Long = 200,
        ): TimeMap {
            val cuts = ArrayList<Bounds>()
            var runStart = -1L
            fun close(end: Long) {
                if (runStart >= 0 && end - runStart >= minSilenceMs) {
                    var a = runStart + keepMs
                    var b = end - keepMs
                    for (w in words) {
                        if (w.endMs <= a || w.startMs >= b) continue
                        if (w.startMs - a >= b - w.endMs) b = w.startMs - 50 else a = w.endMs + 50
                    }
                    if (b - a >= 250) cuts.add(Bounds(a, b))
                }
                runStart = -1
            }
            levelsDb.forEachIndexed { i, db ->
                val t = clip.startMs + i * windowMs
                if (t >= clip.endMs) return@forEachIndexed
                if (db < thresholdDb) { if (runStart < 0) runStart = t } else close(t)
            }
            close(minOf(clip.endMs, clip.startMs + levelsDb.size * windowMs))

            val segs = ArrayList<Bounds>()
            var pos = clip.startMs
            for (c in cuts) {
                if (c.startMs - pos > 100) segs.add(Bounds(pos, c.startMs))
                pos = maxOf(pos, c.endMs)
            }
            if (clip.endMs - pos > 100) segs.add(Bounds(pos, clip.endMs))
            return TimeMap(segs.ifEmpty { listOf(clip) })
        }
    }
}
