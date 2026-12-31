package ru.highlight.studio.core

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Признаки одной секунды исходного видео, полученные из реальных данных. */
data class SignalSecond(
    val rmsDb: Float = -90f,
    val peakDb: Float = -90f,
    val visual: Float = 0f,
    val sceneCuts: Int = 0,
    val chat: Int = 0,
)

data class FoundMoment(
    val bounds: Bounds,
    val score: Float,
    val title: String,
    val reason: String,
)

object MomentFinder {
    private val laughter = listOf("хаха", "ахах", "хех", "ржу", "угар", "смешно", "лол", "кек", "ору", "haha", "lol")
    private val excitement = listOf("вау", "офиге", "охрене", "ничего себе", "жесть", "капец", "боже", "господи", "обалдеть",
        "невероятно", "да ладно", "что это было", "красава", "красиво", "ура", "omg", "wow", "no way", "holy")
    private val tension = listOf("стоп", "тихо", "осторожно", "беги", "помогите", "страшно", "нет нет", "быстрее", "опасно",
        "умираю", "сейчас умру", "run", "careful", "help")
    private val gaming = listOf("убил", "фраг", "клатч", "победа", "выиграл", "эйс", "хедшот", "минус", "босс", "катк",
        "раунд", "лут", "килл", "kill", "ace", "clutch", "headshot", "win", "gg")
    private val explain = listOf("потому что", "значит", "смотрите", "объясн", "во-первых", "во-вторых", "например",
        "на самом деле", "главное", "важно", "секрет", "лайфхак", "совет", "то есть", "because", "tip", "how to")

    private data class Weights(
        val loud: Float, val spike: Float, val speech: Float, val laugh: Float, val excite: Float,
        val tension: Float, val game: Float, val explain: Float, val visual: Float, val chat: Float, val pause: Float,
    )

    private fun weights(s: SearchStyle) = when (s) {
        SearchStyle.MIXED -> Weights(1f, 1f, .5f, 1.2f, 1.2f, .7f, .8f, .5f, .7f, 1.2f, 0f)
        SearchStyle.FUNNY -> Weights(.6f, .8f, .3f, 3f, .6f, 0f, 0f, 0f, .3f, 1.2f, 0f)
        SearchStyle.REACTIONS -> Weights(1.5f, 2f, .2f, 1f, 2.2f, .5f, .3f, 0f, .4f, 1f, 0f)
        SearchStyle.DRAMA -> Weights(.6f, 1.2f, .2f, 0f, .6f, 2.5f, .3f, 0f, .6f, .8f, .8f)
        SearchStyle.GAMING -> Weights(1f, 1.2f, .1f, .3f, 1f, .5f, 2.5f, 0f, 1.5f, 1f, 0f)
        SearchStyle.EXPLAIN -> Weights(0f, 0f, 2f, 0f, 0f, 0f, 0f, 3f, 0f, .3f, -.5f)
        SearchStyle.DYNAMIC -> Weights(1.2f, 1.4f, 1f, .3f, .5f, .3f, .3f, 0f, 2f, .8f, -1f)
    }

    fun db(rms: Float): Float = 20f * log10(max(rms, 0.00003f))

    private fun count(text: String, list: List<String>) = list.count { text.contains(it) }

    fun find(
        seconds: List<SignalSecond>,
        words: List<Word>,
        videoMs: Long,
        style: SearchStyle,
        targetMs: Long = 30_000,
        limit: Int = 10,
    ): List<FoundMoment> {
        val n = if (seconds.isNotEmpty()) seconds.size else ((videoMs + 999) / 1000).toInt()
        if (n <= 0) return emptyList()
        val sig = if (seconds.isNotEmpty()) seconds else List(n) { SignalSecond() }

        val audible = sig.map { it.rmsDb }.filter { it > -70f }
        val mean = if (audible.isEmpty()) -90f else audible.average().toFloat()
        val std = if (audible.size < 2) 1f else max(2f, sqrt(audible.map { (it - mean) * (it - mean) }.average()).toFloat())
        val maxVisual = max(0.0001f, sig.maxOf { it.visual })
        val maxChat = max(1, sig.maxOf { it.chat })
        val avgChat = sig.sumOf { it.chat }.toFloat() / n

        val bySec = Array(n) { StringBuilder() }
        val wordCount = IntArray(n)
        for (w in words) {
            val i = (w.startMs / 1000).toInt()
            if (i in 0 until n) { bySec[i].append(w.text.lowercase()).append(' '); wordCount[i]++ }
        }
        val wt = weights(style)

        class Feat(var loud: Float = 0f, var spike: Float = 0f, var speech: Float = 0f, var laugh: Float = 0f,
                   var excite: Float = 0f, var tension: Float = 0f, var game: Float = 0f, var explain: Float = 0f,
                   var visual: Float = 0f, var chat: Float = 0f, var pause: Float = 0f)

        val feats = Array(n) { i ->
            val s = sig[i]
            val f = Feat()
            if (s.rmsDb > -70f) f.loud = ((s.rmsDb - mean) / std).coerceIn(0f, 3f)
            val prev = (max(0, i - 4) until i).map { sig[it].rmsDb }
            if (prev.isNotEmpty() && s.peakDb > -30f) {
                val jump = s.rmsDb - prev.average().toFloat()
                f.spike = ((jump - 6f) / 6f).coerceIn(0f, 3f)
            }
            // Контекст из соседних секунд, чтобы находить фразы из двух слов.
            val ctx = buildString { append(bySec[i]); if (i + 1 < n) append(bySec[i + 1]) }
            val own = bySec[i].toString()
            if (own.isNotEmpty()) {
                f.laugh = min(2, count(own, laughter)).toFloat()
                f.excite = min(2, count(ctx, excitement)).toFloat()
                f.tension = min(2, count(ctx, tension)).toFloat()
                f.game = min(2, count(own, gaming)).toFloat()
                f.explain = min(2, count(ctx, explain)).toFloat()
            }
            f.speech = (wordCount[i] / 3f).coerceAtMost(1.5f)
            f.pause = if (words.isNotEmpty() && wordCount[i] == 0) 1f else 0f
            f.visual = s.visual / maxVisual + 0.3f * min(2, s.sceneCuts)
            if (s.chat > 0) f.chat = ((s.chat - avgChat) / maxChat * 3f).coerceIn(0f, 3f)
            f
        }

        fun score(f: Feat) = wt.loud * f.loud + wt.spike * f.spike + wt.speech * f.speech + wt.laugh * f.laugh +
            wt.excite * f.excite + wt.tension * f.tension + wt.game * f.game + wt.explain * f.explain +
            wt.visual * f.visual + wt.chat * f.chat + wt.pause * f.pause

        val raw = FloatArray(n) { score(feats[it]) }
        // Сглаживание: пик плюс его окружение.
        val smooth = FloatArray(n) { i ->
            var sum = 0f
            var c = 0
            for (j in max(0, i - 3)..min(n - 1, i + 3)) { sum += raw[j]; c++ }
            sum / c + raw[i] * 0.3f
        }

        val order = (0 until n).sortedByDescending { smooth[it] }
        val out = ArrayList<FoundMoment>()
        for (i in order) {
            if (out.size >= limit) break
            if (smooth[i] <= 0.05f) break
            var b = ClipBounds.aroundPeak(i * 1000L + 500, targetMs, videoMs)
            b = ClipBounds.snapToWords(b, words, videoMs)
            b = ClipBounds.extendToPause(b, words, videoMs)
            if (out.any { overlapRatio(it.bounds, b) > 0.3f }) continue

            val from = (b.startMs / 1000).toInt().coerceIn(0, n - 1)
            val to = (b.endMs / 1000).toInt().coerceIn(from, n - 1)
            val window = (from..to).map { feats[it] }
            val contributions = listOf(
                "громкая реакция" to wt.loud * window.maxOf { it.loud } / 2f,
                "резкий всплеск громкости" to wt.spike * window.maxOf { it.spike },
                "смех или смешные реплики" to wt.laugh * window.maxOf { it.laugh },
                "эмоциональные возгласы" to wt.excite * window.maxOf { it.excite },
                "напряжённые реплики" to wt.tension * window.maxOf { it.tension },
                "игровой эпизод" to wt.game * window.maxOf { it.game },
                "объяснение" to wt.explain * window.maxOf { it.explain },
                "плотная речь" to wt.speech * window.map { it.speech }.average().toFloat(),
                "высокая визуальная активность" to wt.visual * window.map { it.visual }.average().toFloat() * 2f,
                "всплеск чата" to wt.chat * window.maxOf { it.chat },
            ).filter { it.second > 0.35f }.sortedByDescending { it.second }.take(3)

            val phrase = words.filter { it.startMs >= i * 1000L - 2000 && it.startMs < b.endMs }.take(7)
                .joinToString(" ") { it.text }
            val reason = if (contributions.isEmpty()) "Выделяется по совокупности сигналов"
            else contributions.joinToString(", ") { it.first }.replaceFirstChar { it.uppercase() } +
                " (около ${formatTime(i * 1000L)})"
            val title = when {
                phrase.isNotBlank() -> "«" + phrase.take(48) + (if (phrase.length > 48) "…" else "") + "»"
                contributions.isNotEmpty() -> contributions[0].first.replaceFirstChar { it.uppercase() }
                else -> "Момент ${formatTime(b.startMs)}"
            }
            out.add(FoundMoment(b, smooth[i], title, reason))
        }
        return out
    }

    /** Доля пересечения относительно более короткого фрагмента. */
    fun overlapRatio(a: Bounds, b: Bounds): Float {
        val inter = min(a.endMs, b.endMs) - max(a.startMs, b.startMs)
        if (inter <= 0) return 0f
        return inter.toFloat() / max(1L, min(a.durationMs, b.durationMs))
    }

    /** Убирает сильно пересекающиеся, оставляя лучшие; результат отсортирован по оценке. */
    fun dedupe(list: List<FoundMoment>, maxOverlap: Float = 0.3f): List<FoundMoment> {
        val kept = ArrayList<FoundMoment>()
        for (m in list.sortedByDescending { it.score }) if (kept.none { overlapRatio(it.bounds, m.bounds) > maxOverlap }) kept.add(m)
        return kept
    }
}
