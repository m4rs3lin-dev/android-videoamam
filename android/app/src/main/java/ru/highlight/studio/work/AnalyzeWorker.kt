package ru.highlight.studio.work

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.highlight.studio.core.MomentFinder
import ru.highlight.studio.core.SearchStyle
import ru.highlight.studio.data.AnalysisStatus
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.Prefs
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import ru.highlight.studio.data.dao
import ru.highlight.studio.media.AudioDecoder
import ru.highlight.studio.media.RemoteTranscriber
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.media.VoskSession
import java.io.ByteArrayOutputStream

/** Контрольные точки: анализ продолжается с места остановки после перезапуска или повтора. */
class Checkpoint(private val c: Context, private val id: Long) {
    private val file get() = ProjectFiles.checkpoint(c, id)
    fun read(): Map<String, String> =
        if (!file.exists()) emptyMap() else file.readLines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    fun long(key: String) = read()[key]?.toLongOrNull() ?: 0L
    fun put(key: String, value: Any) {
        file.writeText((read() + (key to value.toString())).entries.joinToString("\n") { "${it.key}=${it.value}" })
    }
}

class AnalyzeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val c get() = applicationContext
    private var projectId = 0L
    private var lastReport = 0L

    companion object {
        fun name(id: Long) = "analysis-$id"

        suspend fun start(context: Context, id: Long) {
            context.dao.setAnalysis(id, AnalysisStatus.QUEUED.name, "Ожидает запуска", 0f)
            WorkManager.getInstance(context).enqueueUniqueWork(
                name(id), ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AnalyzeWorker>().setInputData(workDataOf("project" to id)).build(),
            )
        }

        suspend fun cancel(context: Context, id: Long) {
            WorkManager.getInstance(context).cancelUniqueWork(name(id))
            context.dao.setAnalysis(id, AnalysisStatus.CANCELLED.name, "Отменено. Прогресс сохранён.", 0f)
        }
    }

    private suspend fun report(stage: String, p: Float, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastReport < 700) return
        lastReport = now
        c.dao.setRunning(projectId, stage, p)
        showProgress(1000 + projectId.toInt(), "Поиск лучших моментов", stage, p)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        projectId = inputData.getLong("project", 0)
        val project = c.dao.project(projectId) ?: return@withContext Result.failure()
        try {
            val note = analyze(project)
            val found = c.dao.project(projectId) ?: return@withContext Result.failure()
            c.dao.updateProject(found.copy(analysisStatus = AnalysisStatus.DONE.name, analysisStage = "Готово", analysisProgress = 1f, analysisError = "", analysisNote = note))
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val msg = when (e) {
                is OutOfMemoryError -> "Не хватило памяти. Закройте другие приложения и повторите."
                is SecurityException -> "Нет доступа к исходному файлу. Выберите его заново."
                is java.io.FileNotFoundException -> "Исходный файл удалён или перемещён."
                else -> e.message ?: e.javaClass.simpleName
            }
            c.dao.setAnalysis(projectId, AnalysisStatus.ERROR.name, "Ошибка", 0f, msg)
            Result.failure()
        }
    }

    private suspend fun analyze(p: ProjectEntity): String {
        val uri = Uri.parse(p.sourceUri)
        val cp = Checkpoint(c, p.id)
        val prefs = Prefs(c).current()
        val useServer = p.useServer && prefs.serverUrl.isNotBlank()
        val useVosk = !useServer && SpeechModels.installed(c, p.language)
        val engine = when { useServer -> "server"; useVosk -> "vosk"; else -> "none" } + ":" + p.language
        // Если изменился способ распознавания, речь нужно распознать заново.
        if (cp.read()["engine"].let { it != null && it != engine }) ProjectFiles.clearAnalysis(c, p.id)
        cp.put("engine", engine)

        if (p.hasAudio) audioStage(p, uri, cp, useVosk, useServer)
        videoStage(p, uri, cp)

        report("Выбор лучших фрагментов", 0.97f, true)
        val words = ProjectFiles.readWords(c, p.id)
        val style = runCatching { SearchStyle.valueOf(p.searchStyle) }.getOrDefault(SearchStyle.MIXED)
        val limit = (p.durationMs / 120_000).toInt().coerceIn(5, 15)
        val moments = MomentFinder.find(ProjectFiles.signals(c, p.id, p.durationMs), words, p.durationMs, style, p.clipSeconds * 1000L, limit)
        val manual = c.dao.clipList(p.id).filter { it.manual }
        c.dao.deleteAutoClips(p.id)
        val defaults = prefs.defaultClipJson
        for (m in moments) {
            if (manual.any { it.startMs == m.bounds.startMs && it.endMs == m.bounds.endMs }) continue
            c.dao.insertClip(ClipEntity(projectId = p.id, startMs = m.bounds.startMs, endMs = m.bounds.endMs, title = m.title,
                reason = m.reason, score = m.score, settingsJson = defaults))
        }

        val speech = when {
            !p.hasAudio -> "В видео нет звука: анализировались только кадры."
            useServer -> "Речь распознана на вашем сервере."
            useVosk -> "Речь распознана на устройстве."
            else -> "Речь не распознавалась: модель не установлена. Учтены только громкость и кадры."
        }
        val chat = if (p.chatImported) " Учтён импортированный чат." else ""
        return if (moments.isEmpty()) "$speech Явных моментов не найдено — добавьте клип вручную." else speech + chat
    }

    private suspend fun audioStage(p: ProjectEntity, uri: Uri, cp: Checkpoint, useVosk: Boolean, useServer: Boolean) {
        if (cp.read()["audioDone"] == "true") return
        val resume = cp.long("audioMs") / 100 * 100
        // Отбрасываем всё, что записано после контрольной точки.
        val levelsFile = ProjectFiles.audio(c, p.id)
        val keptLevels = if (levelsFile.exists()) levelsFile.readLines().take((resume / 100).toInt()) else emptyList()
        levelsFile.writeText(keptLevels.joinToString("") { it + "\n" })
        val kept = ProjectFiles.readWords(c, p.id).filter { it.startMs < resume }
        ProjectFiles.words(c, p.id).delete()
        ProjectFiles.appendWords(c, p.id, kept)

        val settings = Prefs(c).current()
        val job = kotlin.coroutines.coroutineContext
        var vosk: VoskSession? = null
        if (useVosk) {
            report("Загрузка модели распознавания", 0.01f, true)
            vosk = VoskSession(c, p.language)
        }
        try {
            val rows = StringBuilder()
            var saved = resume
            val server = ByteArrayOutputStream()
            var serverStart = resume
            val pendingWords = ArrayList<ru.highlight.studio.core.Word>()
            var position = resume
            var finalizedAt = resume
            val stage = if (useVosk) "Распознавание речи и анализ звука" else "Анализ звука"

            fun checkpoint(at: Long) {
                levelsFile.appendText(rows.toString())
                rows.clear()
                ProjectFiles.appendWords(c, p.id, pendingWords)
                pendingWords.clear()
                cp.put("audioMs", at)
                saved = at
            }

            // Декодируем кусками по 5 минут: так между кусками можно отправлять данные и отменять задачу.
            while (position < p.durationMs) {
                job.ensureActive()
                val end = minOf(position + 300_000, p.durationMs)
                val pieceStart = position
                var lastMs = position
                var progressAt = 0L
                var cancelled = false
                AudioDecoder.decode(c, uri, pieceStart, end) { pcm, n, t ->
                    if (!job[kotlinx.coroutines.Job]!!.isActive) { cancelled = true; return@decode false }
                    val (rms, peak) = AudioDecoder.levels(pcm, n)
                    // Индекс строки = время/100 мс; пропуски заполняются тишиной.
                    while (lastMs + 100 <= t) { rows.append("-90;-90\n"); lastMs += 100 }
                    if (lastMs < end) { rows.append("$rms;$peak\n"); lastMs += 100 }
                    vosk?.let { v ->
                        val words = v.feed(pcm, n, t)
                        if (words != null) { pendingWords += words; finalizedAt = t + 100 }
                        else if (t - finalizedAt > 90_000) { pendingWords += v.finish(); finalizedAt = t + 100 }
                    }
                    if (useServer) {
                        val b = java.nio.ByteBuffer.allocate(n * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                        b.asShortBuffer().put(pcm, 0, n)
                        server.write(b.array())
                    }
                    if (t - progressAt > 3_000) {
                        progressAt = t
                        kotlinx.coroutines.runBlocking { report("$stage: ${ru.highlight.studio.core.formatTime(t)}", 0.02f + 0.73f * t / p.durationMs) }
                    }
                    // Контрольная точка там, где распознаватель закончил реплику (без распознавания — каждые 30 с).
                    if (vosk != null) { if (finalizedAt == t + 100 && finalizedAt - saved >= 30_000) checkpoint(lastMs) }
                    else if (!useServer && lastMs - saved >= 30_000) checkpoint(lastMs)
                    true
                }
                job.ensureActive()
                if (cancelled) throw CancellationException()
                while (lastMs + 100 <= end) { rows.append("-90;-90\n"); lastMs += 100 }
                position = end
                if (useServer) {
                    report("Отправка звука на ваш сервер", 0.02f + 0.73f * end / p.durationMs, true)
                    pendingWords += RemoteTranscriber.transcribe(settings.serverUrl, settings.serverToken, p.language, server.toByteArray(), serverStart)
                    server.reset()
                    serverStart = end
                    checkpoint(end)
                }
            }
            vosk?.let { pendingWords += it.finish() }
            checkpoint(p.durationMs)
            cp.put("audioDone", true)
        } finally {
            vosk?.close()
        }
    }

    private suspend fun videoStage(p: ProjectEntity, uri: Uri, cp: Checkpoint) {
        if (cp.read()["videoDone"] == "true") return
        val step = maxOf(2_000L, p.durationMs / 1500)
        val file = ProjectFiles.video(c, p.id)
        var t = cp.long("videoMs")
        val kept = if (file.exists()) file.readLines().filter { (it.substringBefore(';').toLongOrNull() ?: Long.MAX_VALUE) < t } else emptyList()
        file.writeText(kept.joinToString("") { it + "\n" })
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(c, uri)
            var prev: IntArray? = null
            val rows = StringBuilder()
            var i = 0
            while (t < p.durationMs) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val frame = MediaTools.scaled(r, t, 96, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (frame != null) {
                    val cur = luma(frame)
                    val diff = prev?.takeIf { it.size == cur.size }?.let { old ->
                        cur.indices.sumOf { kotlin.math.abs(cur[it] - old[it]) }.toFloat() / cur.size / 255f
                    } ?: 0f
                    rows.append("$t;$diff\n")
                    prev = cur
                    frame.recycle()
                }
                t += step
                if (++i % 25 == 0) {
                    file.appendText(rows.toString()); rows.clear(); cp.put("videoMs", t)
                }
                report("Анализ кадров: ${ru.highlight.studio.core.formatTime(t)}", 0.76f + 0.2f * t / p.durationMs)
            }
            file.appendText(rows.toString())
            cp.put("videoDone", true)
        } finally {
            r.release()
        }
    }

    private fun luma(b: Bitmap): IntArray {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) {
            val v = px[i]
            px[i] = ((v shr 16 and 255) * 3 + (v shr 8 and 255) * 6 + (v and 255)) / 10
        }
        return px
    }
}
