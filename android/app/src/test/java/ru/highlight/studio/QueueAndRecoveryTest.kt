package ru.highlight.studio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import ru.highlight.studio.core.BrandSettings
import ru.highlight.studio.core.BuiltInPresets
import ru.highlight.studio.core.Fonts
import ru.highlight.studio.core.JobStatus
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.QueueItem
import ru.highlight.studio.core.QueueLogic
import ru.highlight.studio.core.SubtitleStyle
import ru.highlight.studio.core.parseStyle
import ru.highlight.studio.core.toJson
import ru.highlight.studio.data.AppDb
import ru.highlight.studio.data.ClipEntity
import ru.highlight.studio.data.ImportException
import ru.highlight.studio.data.MediaTools
import ru.highlight.studio.data.PresetEntity
import ru.highlight.studio.data.ProjectEntity
import ru.highlight.studio.data.ProjectFiles
import ru.highlight.studio.data.RenderJobEntity
import ru.highlight.studio.media.OverlayPainter
import ru.highlight.studio.work.Checkpoint
import ru.highlight.studio.work.RenderQueue
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueueAndRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun open(name: String) = Room.databaseBuilder(context, AppDb::class.java, name).allowMainThreadQueries().build()
    private val project = ProjectEntity(title = "p", sourceUri = "content://x", ownsSource = false, durationMs = 60_000, width = 1920, height = 1080, hasAudio = true)

    @Test fun queueOrderAndRecoveryRules() {
        val items = listOf(QueueItem(1, JobStatus.RUNNING, 5), QueueItem(2, JobStatus.QUEUED, 9), QueueItem(3, JobStatus.QUEUED, 7))
        assertEquals(3L, QueueLogic.next(items)!!.id)
        assertEquals(1L, QueueLogic.next(QueueLogic.recover(items, false))!!.id)
        assertEquals(items, QueueLogic.recover(items, true))
    }

    @Test fun projectAndQueueSurviveRestart() = runBlocking {
        var db = open("t.db")
        val pid = db.dao().insertProject(project)
        val cid = db.dao().insertClip(ClipEntity(projectId = pid, startMs = 1, endMs = 5000, title = "c"))
        val jid = db.dao().insertJob(RenderJobEntity(projectId = pid, clipId = cid, title = "c", startMs = 1, endMs = 5000, settingsJson = "", status = "RUNNING"))
        db.close()
        db = open("t.db")
        assertEquals("p", db.dao().project(pid)!!.title)
        assertEquals(1, RenderQueue.recover(db.dao(), workerAlive = false))
        assertEquals("QUEUED", db.dao().job(jid)!!.status)
        assertEquals(jid, RenderQueue.nextJob(db.dao())!!.id)
        db.dao().deleteProject(pid)
        assertNull(db.dao().clip(cid))
        db.close()
    }

    @Test fun customPresetsAreSavedAndReplaced() = runBlocking {
        val db = open("p.db")
        db.dao().savePreset(PresetEntity(name = "Мой", styleJson = SubtitleStyle(sizePct = 9f).toJson()))
        db.dao().savePreset(PresetEntity(name = "Мой", styleJson = BuiltInPresets[0].second.toJson()))
        val list = db.dao().presets().first()
        assertEquals(1, list.size)
        assertEquals(BuiltInPresets[0].second, parseStyle(list[0].styleJson))
        db.close()
    }

    @Test fun analysisCheckpointPersists() {
        Checkpoint(context, 7).put("audioMs", 30_000)
        Checkpoint(context, 7).put("videoMs", 5000)
        assertEquals(30_000L, Checkpoint(context, 7).long("audioMs"))
        ProjectFiles.appendWords(context, 7, listOf(ru.highlight.studio.core.Word("а", 1, 2)))
        assertEquals("а", ProjectFiles.readWords(context, 7)[0].text)
        ProjectFiles.clearAnalysis(context, 7)
        assertEquals(0L, Checkpoint(context, 7).long("audioMs"))
    }

    @Test fun corruptedImportFailsWithMessage() = runBlocking {
        val f = File(context.cacheDir, "bad.mp4").apply { writeText("это не видео") }
        val error = runCatching { MediaTools.importVideo(context, Uri.fromFile(f), true) }.exceptionOrNull()
        assertTrue(error is ImportException)
    }

    @Test fun allFontsAndStylesDrawSubtitles() {
        val bmp = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888)
        for (style in Fonts.keys.map { SubtitleStyle(font = it) } + BuiltInPresets.map { it.second }) {
            bmp.eraseColor(0)
            val painter = OverlayPainter(context, style, true, BrandSettings(watermark = "@me", title = "Заголовок"),
                listOf(Phrase(0, 2000, "Привет мир").let { it.copy(words = ru.highlight.studio.core.Subtitles.retime(it)) }))
            val bounds = painter.draw(Canvas(bmp), 540, 960, 1000, 1000)!!
            assertTrue(bounds.width() > 0 && bounds.width() <= 560)
            val px = IntArray(540 * 960).also { bmp.getPixels(it, 0, 540, 0, 0, 540, 960) }
            assertTrue(px.count { it ushr 24 > 0 } > 500)
        }
    }
}
