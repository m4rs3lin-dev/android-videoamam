package ru.highlight.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.highlight.studio.core.AudioMath
import ru.highlight.studio.core.ChatParser
import ru.highlight.studio.core.ImportRules
import ru.highlight.studio.core.LayoutMath
import ru.highlight.studio.core.LayoutMode
import ru.highlight.studio.core.LayoutSettings
import ru.highlight.studio.core.NRect
import ru.highlight.studio.core.ProbeResult
import ru.highlight.studio.media.GainProcessor
import ru.highlight.studio.media.RemoteTranscriber
import ru.highlight.studio.media.SpeechModels
import ru.highlight.studio.twitch.TwitchParse
import ru.highlight.studio.twitch.VodSort
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImportAndErrorsTest {
    private val ok = ProbeResult(true, 60_000, 1920, 1080, true)

    @Test fun rejectsBrokenFiles() {
        assertNull(ImportRules.validate(ok))
        assertNotNull(ImportRules.validate(ok.copy(error = "IOException")))
        assertNotNull(ImportRules.validate(ok.copy(hasVideo = false)))
        assertNotNull(ImportRules.validate(ok.copy(durationMs = 10)))
        assertNotNull(ImportRules.validate(ok, 0))
        assertTrue(!ImportRules.hasSpace(200_000_000, 100_000_000))
    }

    @Test fun parsesImportedChat() {
        assertEquals(listOf(5, 3723), ChatParser.parse("[1:02:03] a: hi\n[0:05] b: ok\nмусор"))
        assertEquals(listOf(12), ChatParser.parse("12.7,user,msg"))
        assertEquals(listOf(3, 9), ChatParser.parse("""{"comments":[{"content_offset_seconds":9},{"content_offset_seconds":3}]}"""))
        assertTrue(ChatParser.parse("{не json").isEmpty())
    }

    @Test fun parsesTwitchAndSortsVods() {
        val body = """{"data":[{"id":"1","title":"Игра","created_at":"2025-01-02T00:00:00Z","duration":"1h2m3s","thumbnail_url":"https://x/%{width}x%{height}.jpg","type":"archive","view_count":5},
            {"id":"2","title":"Чат","created_at":"2025-02-02T00:00:00Z","duration":"5m","type":"upload","view_count":50}],"pagination":{"cursor":"abc"}}"""
        val vods = TwitchParse.vods(body)
        assertEquals(3723, vods[0].durationSec)
        assertEquals("https://x/320x180.jpg", vods[0].thumbnail)
        assertEquals("abc", TwitchParse.cursor(body))
        assertEquals("2", TwitchParse.filterSort(vods, "", null, VodSort.NEWEST)[0].id)
        assertEquals("1", TwitchParse.filterSort(vods, "", null, VodSort.LONGEST)[0].id)
        assertEquals(listOf("1"), TwitchParse.filterSort(vods, "игр", "archive", VodSort.VIEWS).map { it.id })
    }

    @Test fun modelArchiveCannotEscapeFolder() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry("m/../../evil")); z.write(1) }
        }.toByteArray()
        val dir = File.createTempFile("model", "").apply { delete() }
        try { SpeechModels.unzip(ByteArrayInputStream(zip), dir); fail() } catch (_: IOException) {}
        assertTrue(!dir.exists())
    }

    @Test fun layoutKeepsTargetAspect() {
        val p = LayoutMath.plan(LayoutSettings(), 1920, 1080, 1080, 1920)
        assertEquals(9f / 16f, p.main.src.w * 1920 / (p.main.src.h * 1080), 0.001f)
        val split = LayoutMath.plan(LayoutSettings(mode = LayoutMode.SPLIT.name), 1920, 1080, 1080, 1920)
        assertNotNull(split.overlay)
        assertEquals(1f, split.main.dst.h + split.overlay!!.dst.h, 0.001f)
        val pip = LayoutMath.plan(LayoutSettings(mode = LayoutMode.PIP.name, pipX = 1f, pipY = 0f), 1920, 1080, 1080, 1920).overlay!!.dst
        assertTrue(pip.x >= 0 && pip.x + pip.w <= 1.001f && pip.y >= 0)
        val fit = LayoutMath.plan(LayoutSettings(mode = LayoutMode.FIT_BLUR.name), 1920, 1080, 1080, 1920)
        assertTrue(fit.blurBackground && fit.main.src == NRect(0f, 0f, 1f, 1f) && fit.main.dst.w == 1f)
    }

    @Test fun audioProcessing() {
        assertTrue(AudioMath.normalizeGain(listOf(-30f to -20f)) > 1f)
        assertEquals(1f, AudioMath.normalizeGain(listOf(-90f to -90f)), 0f)
        val g = GainProcessor(1f, 0, 10_000, 1000, 1000, listOf(2000L..3000L))
        assertEquals(0.5f, g.factor(500), 0.01f)
        assertEquals(0f, g.factor(2500), 0f)
        assertEquals(0f, g.factor(10_000), 0.01f)
        assertEquals(44 + 4, RemoteTranscriber.wav(ByteArray(4)).size)
        assertEquals(1500L, RemoteTranscriber.parse("""{"words":[{"w":" Да.","s":0.5,"e":0.9}]}""", 1000)[0].startMs)
        assertTrue(runCatching { RemoteTranscriber.transcribe("http://x", "", "ru", ByteArray(0), 0) }.isFailure)
    }
}
