package ru.highlight.studio

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import ru.highlight.studio.core.AudioSettings
import ru.highlight.studio.core.BrandSettings
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.ExportSettings
import ru.highlight.studio.core.LayoutMode
import ru.highlight.studio.core.LayoutSettings
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import ru.highlight.studio.data.dao
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.work.AnalyzeWorker
import ru.highlight.studio.work.RenderQueue
import java.io.File

/**
 * Сквозная проверка на устройстве: импорт → анализ → рендер. Использует настоящие кодеки, GL и WorkManager.
 * Если в filesDir лежит model-en.zip (модель Vosk), проверяется и распознавание речи.
 */
@RunWith(AndroidJUnit4::class)
class PipelineTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun log(s: String) { Log.i("PIPELINE", s) }

    @Test fun importAnalyzeAndRender() = runBlocking {
        val video = File(context.filesDir, "it.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("sample.mp4").use { i -> video.outputStream().use { i.copyTo(it) } }
        val zip = File(context.filesDir, "model-en.zip")
        if (zip.exists()) SpeechModels.importZip(context, Uri.fromFile(zip), SpeechModels.byLang("en"))
        val speech = SpeechModels.installed(context, "en")
        val template = ProjectEntity(title = "Проверка", sourceUri = "", ownsSource = true, durationMs = 0, width = 0, height = 0,
            hasAudio = false, language = "en", rightsConfirmed = true, clipSeconds = 15)
        val id = MediaTools.importVideo(context, Uri.fromFile(video), true, template)
        log("imported, speech=$speech ${context.dao.project(id)}")

        AnalyzeWorker.start(context, id)
        var status = ""
        for (i in 0 until 900) {
            delay(1000)
            val p = context.dao.project(id)!!
            if (p.analysisStage != status) { status = p.analysisStage; log("analysis: ${p.analysisStatus} $status") }
            if (p.analysisStatus == "DONE" || p.analysisStatus == "ERROR") break
        }
        val p = context.dao.project(id)!!
        assertEquals(p.analysisError, "DONE", p.analysisStatus)
        val words = ProjectFiles.readWords(context, id)
        log("note=${p.analysisNote} words=${words.joinToString(" ") { it.text }}")
        context.dao.clipList(id).forEach { log("moment ${it.startMs}-${it.endMs} ${it.title} :: ${it.reason}") }
        assertTrue(context.dao.clipList(id).isNotEmpty())
        if (speech) assertTrue(words.isNotEmpty())

        val settings = ClipSettings(
            layout = LayoutSettings(mode = LayoutMode.SPLIT.name),
            audio = AudioSettings(removeSilence = true, musicUri = Uri.fromFile(video).toString(), musicVolume = 0.1f),
            brand = BrandSettings(title = "Проверка рендера", watermark = "@highlight"),
            export = ExportSettings(shortSide = 540, fps = 24),
        )
        val clip = ClipEntity(projectId = id, startMs = 18_000, endMs = 27_000, title = "Тест", settingsJson = settings.toJson())
        RenderQueue.add(context, p, clip.copy(id = context.dao.insertClip(clip)))
        var job = context.dao.jobList().first { it.projectId == id }
        for (i in 0 until 1500) {
            delay(1000)
            val j = context.dao.job(job.id)!!
            if (j.stage != job.stage) log("render: ${j.status} ${j.stage} ${j.error}")
            job = j
            if (j.status == "DONE" || j.status == "ERROR") break
        }
        assertEquals(job.error, "DONE", job.status)
        val out = MediaTools.probe(context, Uri.parse(job.outputUri))
        log("output=$out srt=${job.srtUri} cover=${job.coverUri}")
        assertEquals(540, out.width)
        assertEquals(960, out.height)
        assertTrue(out.hasAudio && out.durationMs in 2000..10_000)
        if (speech) assertTrue(job.srtUri.isNotBlank())
    }

    /** Только рендер с ручными субтитрами — быстрая проверка GL, кодеков и микширования. */
    @Test fun renderOnly() = runBlocking {
        val video = File(context.filesDir, "it.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("sample.mp4").use { i -> video.outputStream().use { i.copyTo(it) } }
        val id = MediaTools.importVideo(context, Uri.fromFile(video), true)
        val p = context.dao.project(id)!!
        val phrase = ru.highlight.studio.core.Phrase(20_000, 23_000, "Вот это да")
        val settings = ClipSettings(
            layout = LayoutSettings(mode = LayoutMode.SPLIT.name),
            audio = AudioSettings(removeSilence = true, musicUri = Uri.fromFile(video).toString(), musicVolume = 0.1f),
            brand = BrandSettings(title = "Проверка", watermark = "@highlight"),
            export = ExportSettings(shortSide = 540, fps = 24),
            phrases = listOf(phrase),
        )
        val clip = ClipEntity(projectId = id, startMs = 19_500, endMs = 23_500, title = "Рендер", settingsJson = settings.toJson())
        RenderQueue.add(context, p, clip.copy(id = context.dao.insertClip(clip)))
        var job = context.dao.jobList().first { it.projectId == id }
        for (i in 0 until 600) {
            delay(1000)
            val j = context.dao.job(job.id)!!
            if (j.stage != job.stage || i % 20 == 0) log("render: ${j.status} ${j.stage} ${j.progress} ${j.error}")
            job = j
            if (j.status == "DONE" || j.status == "ERROR") break
        }
        assertEquals(job.error, "DONE", job.status)
        val out = MediaTools.probe(context, Uri.parse(job.outputUri))
        log("output=$out srt=${job.srtUri} cover=${job.coverUri}")
        assertEquals(540, out.width)
        assertEquals(960, out.height)
        assertTrue(out.hasAudio && out.durationMs in 2000..6_000)
        assertTrue(job.srtUri.isNotBlank() && job.coverUri.isNotBlank())
    }
}
