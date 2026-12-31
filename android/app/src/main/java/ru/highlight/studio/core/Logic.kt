package ru.highlight.studio.core

enum class JobStatus(val title: String) {
    QUEUED("В очереди"), RUNNING("Рендеринг"), DONE("Готово"), ERROR("Ошибка"), CANCELLED("Отменено")
}

data class QueueItem(val id: Long, val status: JobStatus, val createdAt: Long)

object QueueLogic {
    fun next(items: List<QueueItem>): QueueItem? =
        items.filter { it.status == JobStatus.QUEUED }.minWithOrNull(compareBy<QueueItem> { it.createdAt }.thenBy { it.id })

    /** После перезапуска: «выполняющиеся» без живого обработчика возвращаются в очередь. */
    fun recover(items: List<QueueItem>, workerAlive: Boolean): List<QueueItem> =
        if (workerAlive) items else items.map { if (it.status == JobStatus.RUNNING) it.copy(status = JobStatus.QUEUED) else it }

    fun canRetry(s: JobStatus) = s == JobStatus.ERROR || s == JobStatus.CANCELLED
    fun canCancel(s: JobStatus) = s == JobStatus.QUEUED || s == JobStatus.RUNNING
}

data class ProbeResult(
    val hasVideo: Boolean, val durationMs: Long, val width: Int, val height: Int,
    val hasAudio: Boolean, val fps: Int = 0, val error: String? = null,
)

object ImportRules {
    /** null — файл подходит, иначе понятное сообщение об ошибке. */
    fun validate(p: ProbeResult, sizeBytes: Long = -1): String? = when {
        p.error != null -> "Не удалось открыть файл: он повреждён или формат не поддерживается (${p.error})."
        sizeBytes == 0L -> "Файл пустой."
        !p.hasVideo -> "В файле нет видеодорожки."
        p.width <= 0 || p.height <= 0 -> "Не удалось определить размер кадра — файл повреждён."
        p.durationMs < 1000 -> "Видео слишком короткое (меньше секунды) или повреждено."
        else -> null
    }

    fun hasSpace(freeBytes: Long, neededBytes: Long, reserve: Long = 150L * 1024 * 1024) = freeBytes >= neededBytes + reserve

    fun estimateOutputBytes(durationMs: Long, width: Int, height: Int): Long =
        durationMs / 1000 * (bitrate(width, height) + 192_000) / 8

    fun bitrate(width: Int, height: Int): Int = (width.toLong() * height * 5).toInt().coerceIn(2_000_000, 14_000_000)
}

/** Черновик описания и хештегов — всегда редактируется пользователем, ничего не публикуется. */
object DraftText {
    fun description(title: String, channel: String?): String =
        title.trim('«', '»') + if (!channel.isNullOrBlank()) " — момент со стрима $channel" else " — лучший момент стрима"

    fun hashtags(channel: String?, style: SearchStyle): String {
        val extra = when (style) {
            SearchStyle.FUNNY -> "#смешное #юмор"
            SearchStyle.REACTIONS -> "#реакция #эмоции"
            SearchStyle.DRAMA -> "#напряжённыймомент"
            SearchStyle.GAMING -> "#игры #гейминг"
            SearchStyle.EXPLAIN -> "#полезное #советы"
            SearchStyle.DYNAMIC -> "#экшн"
            SearchStyle.MIXED -> "#хайлайты"
        }
        val ch = channel?.filter { it.isLetterOrDigit() || it == '_' }?.takeIf { it.isNotEmpty() }?.let { " #$it" } ?: ""
        return "#shorts #стрим $extra$ch"
    }
}

object AudioMath {
    /** Коэффициент нормализации: средняя громкость речи к -16 дБ, не допуская клиппинга пиков. */
    fun normalizeGain(levels: List<Pair<Float, Float>>): Float {
        val loud = levels.filter { it.first > -50f }
        if (loud.isEmpty()) return 1f
        val rms = 10 * kotlin.math.log10(loud.sumOf { Math.pow(10.0, it.first / 10.0) } / loud.size).toFloat()
        val peak = loud.maxOf { it.second }
        val db = minOf(-16f - rms, -1f - peak + 3f).coerceIn(-9f, 18f)
        return Math.pow(10.0, db / 20.0).toFloat()
    }
}
