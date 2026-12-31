package ru.highlight.studio.core

object Subtitles {
    private const val PAUSE_MS = 600L

    /** Группирует слова в фразы по паузам и максимальной длине. */
    fun group(words: List<Word>, maxChars: Int, maxLines: Int): List<Phrase> {
        val limit = (maxChars * maxLines.coerceIn(1, 2)).coerceAtLeast(8)
        val out = ArrayList<Phrase>()
        var cur = ArrayList<Word>()
        var len = 0
        fun flush() {
            if (cur.isNotEmpty()) out.add(Phrase(cur.first().startMs, cur.last().endMs, cur.joinToString(" ") { it.text }, cur))
            cur = ArrayList()
            len = 0
        }
        for (w in words) {
            if (cur.isNotEmpty() && (w.startMs - cur.last().endMs > PAUSE_MS || len + 1 + w.text.length > limit ||
                    cur.last().text.lastOrNull() in listOf('.', '!', '?'))) flush()
            len += w.text.length + if (cur.isEmpty()) 0 else 1
            cur.add(w)
        }
        flush()
        return out
    }

    /** Разбивает слова фразы на строки (возвращает индексы слов). */
    fun wrap(words: List<String>, maxChars: Int, maxLines: Int): List<IntRange> {
        if (words.isEmpty()) return emptyList()
        val lines = maxLines.coerceIn(1, 2)
        val total = words.sumOf { it.length } + words.size - 1
        if (lines == 1 || total <= maxChars) return listOf(words.indices)
        // Две максимально ровные строки.
        var best = 1
        var bestLen = Int.MAX_VALUE
        for (i in 1 until words.size) {
            val a = words.subList(0, i).joinToString(" ").length
            val b = words.subList(i, words.size).joinToString(" ").length
            if (maxOf(a, b) < bestLen) { bestLen = maxOf(a, b); best = i }
        }
        return if (words.size == 1) listOf(words.indices) else listOf(0 until best, best until words.size)
    }

    /**
     * После ручной правки текста распределяет тайминги слов: если число слов совпадает —
     * сохраняет тайминги, иначе делит длительность пропорционально длине слов.
     */
    fun retime(p: Phrase): List<Word> {
        val tokens = p.text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val w = p.words
        if (w.size == tokens.size && w.first().startMs >= p.startMs - 50 && w.last().endMs <= p.endMs + 50) {
            return tokens.mapIndexed { i, t -> w[i].copy(text = t) }
        }
        val dur = (p.endMs - p.startMs).coerceAtLeast(1)
        val total = tokens.sumOf { it.length + 1 }
        var acc = 0
        return tokens.map { t ->
            val s = p.startMs + dur * acc / total
            acc += t.length + 1
            Word(t, s, p.startMs + dur * acc / total)
        }
    }

    fun parseDictionary(text: String): Map<String, String> = text.lines().mapNotNull { line ->
        val i = line.indexOf('=')
        if (i <= 0) null else line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim()
    }.filter { it.first.isNotEmpty() && it.second.isNotEmpty() }.toMap()

    private fun core(token: String) = token.trim { !it.isLetterOrDigit() }

    /** Словарь имён и терминов: замена целых слов с сохранением пунктуации. */
    fun applyDictionary(token: String, dict: Map<String, String>): String {
        val c = core(token)
        if (c.isEmpty()) return token
        val r = dict[c.lowercase()] ?: return token
        return token.replace(c, r)
    }

    fun wordList(text: String): Set<String> = text.split(',', '\n', ';', ' ').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    /** «слово*» в списке означает совпадение по началу слова. */
    fun matches(token: String, list: Set<String>): Boolean {
        val c = core(token).lowercase()
        if (c.isEmpty()) return false
        return list.any { if (it.endsWith("*")) c.startsWith(it.dropLast(1)) else c == it }
    }

    /** Применяет словарь и цензуру к фразе. */
    fun process(p: Phrase, settings: TextSettings): Phrase {
        val dict = parseDictionary(settings.dictionary)
        val bad = wordList(settings.censorWords)
        val words = retime(p).mapNotNull { w ->
            var t = applyDictionary(w.text, dict)
            if (settings.mode != CensorMode.OFF && matches(t, bad)) {
                t = when (settings.mode) {
                    CensorMode.HIDE -> return@mapNotNull null
                    else -> "***"
                }
            }
            w.copy(text = t)
        }
        return p.copy(words = words, text = words.joinToString(" ") { it.text })
    }

    /** Интервалы, которые надо заглушить (время исходного видео). */
    fun muteIntervals(phrases: List<Phrase>, settings: TextSettings): List<LongRange> {
        if (settings.mode != CensorMode.MUTE) return emptyList()
        val bad = wordList(settings.censorWords)
        val dict = parseDictionary(settings.dictionary)
        return phrases.flatMap { retime(it) }.filter { matches(it.text, bad) || matches(applyDictionary(it.text, dict), bad) }
            .map { (it.startMs - 80).coerceAtLeast(0)..(it.endMs + 80) }
    }

    private fun srtTime(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return "%02d:%02d:%02d,%03d".format(t / 3_600_000, t / 60_000 % 60, t / 1000 % 60, t % 1000)
    }

    /** SRT в шкале готового ролика. */
    fun toSrt(phrases: List<Phrase>, map: TimeMap, showSpeakers: Boolean = false): String {
        val sb = StringBuilder()
        var n = 1
        for (p in phrases.sortedBy { it.startMs }) {
            if (p.text.isBlank()) continue
            val range = map.mapRange(p.startMs, p.endMs) ?: continue
            val prefix = if (showSpeakers && p.speaker.isNotBlank()) "${p.speaker}: " else ""
            sb.append(n++).append('\n').append(srtTime(range.first)).append(" --> ").append(srtTime(range.last)).append('\n')
                .append(prefix).append(p.text).append("\n\n")
        }
        return sb.toString()
    }
}
