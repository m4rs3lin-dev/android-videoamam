package ru.highlight.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.BuiltInPresets
import ru.highlight.studio.core.CensorMode
import ru.highlight.studio.core.ClipSettings
import ru.highlight.studio.core.Phrase
import ru.highlight.studio.core.SubtitleStyle
import ru.highlight.studio.core.Subtitles
import ru.highlight.studio.core.TextSettings
import ru.highlight.studio.core.TimeMap
import ru.highlight.studio.core.Word
import ru.highlight.studio.core.parseStyle
import ru.highlight.studio.core.toJson

class SubtitleTest {
    private val words = listOf(Word("привет", 0, 400), Word("всем", 450, 800), Word("это", 2000, 2300), Word("стрим", 2350, 2900))

    @Test fun groupsByPauseAndLength() {
        assertEquals(listOf("привет всем", "это стрим"), Subtitles.group(words, 20, 2).map { it.text })
        assertEquals(4, Subtitles.group(words, 8, 1).size)
    }

    @Test fun wrapsIntoAtMostTwoLines() {
        assertEquals(2, Subtitles.wrap(listOf("очень", "длинная", "фраза", "субтитров"), 12, 2).size)
        assertEquals(1, Subtitles.wrap(listOf("очень", "длинная", "фраза"), 12, 1).size)
    }

    @Test fun dictionaryAndCensorship() {
        val p = Phrase(0, 2000, "Привет, виталик блин!")
        val r = Subtitles.process(p, TextSettings(CensorMode.REPLACE.name, "блин", "виталик=Виталик"))
        assertEquals("Привет, Виталик ***", r.text)
        assertEquals("Привет, виталик", Subtitles.process(p, TextSettings(CensorMode.HIDE.name, "бли*")).text)
        val mute = Subtitles.muteIntervals(listOf(p), TextSettings(CensorMode.MUTE.name, "блин"))
        assertEquals(1, mute.size)
        assertTrue(mute[0].first > 500)
    }

    @Test fun editedTextKeepsTimingsInsidePhrase() {
        val p = Phrase(1000, 3000, "один два три", listOf(Word("x", 1000, 1500)))
        val w = Subtitles.retime(p)
        assertEquals(3, w.size)
        assertEquals(1000, w.first().startMs)
        assertEquals(3000, w.last().endMs)
    }

    @Test fun srtUsesOutputTimelineAfterCuts() {
        val map = TimeMap(listOf(Bounds(10_000, 12_000), Bounds(15_000, 18_000)))
        val srt = Subtitles.toSrt(listOf(Phrase(15_500, 16_000, "Тест"), Phrase(13_000, 14_000, "вырезано")), map)
        assertEquals("1\n00:00:02,500 --> 00:00:03,000\nТест\n\n", srt)
    }

    @Test fun silenceRemovalKeepsWords() {
        val levels = List(100) { if (it < 20 || it >= 70) -15f else -60f }
        val map = TimeMap.withoutSilence(Bounds(0, 10_000), levels, 100, emptyList(), 900)
        assertEquals(listOf(Bounds(0, 2200), Bounds(6800, 10_000)), map.segments)
        assertNull(map.toOutput(5000))
        assertEquals(5400L, map.outputMs)
        val withWord = TimeMap.withoutSilence(Bounds(0, 10_000), levels, 100, listOf(Word("тихо", 4000, 4500)), 900)
        assertTrue(withWord.toOutput(4200) != null)
    }

    @Test fun settingsAndPresetsRoundTrip() {
        val s = ClipSettings(subtitles = SubtitleStyle(font = "rubik", sizePct = 8f, posY = 0.3f), phrases = listOf(Phrase(1, 2, "a")))
        assertEquals(s, ClipSettings.parse(s.toJson()))
        assertEquals(ClipSettings(), ClipSettings.parse("{broken"))
        BuiltInPresets.forEach { assertEquals(it.second, parseStyle(it.second.toJson())) }
        assertEquals(listOf("Игровой", "Яркий", "Кино", "Минималистичный", "Мемный"), BuiltInPresets.map { it.first })
    }
}
