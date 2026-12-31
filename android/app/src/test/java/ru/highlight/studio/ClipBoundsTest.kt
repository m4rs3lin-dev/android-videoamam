package ru.highlight.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.ClipBounds
import ru.highlight.studio.core.Word

class ClipBoundsTest {
    @Test fun clampsInsideVideoWithMinimumLength() {
        assertEquals(Bounds(0, 3000), ClipBounds.clamp(-500, 100, 60_000))
        assertEquals(Bounds(57_000, 60_000), ClipBounds.clamp(59_900, 70_000, 60_000))
        assertEquals(Bounds(0, 2000), ClipBounds.clamp(500, 900, 2000))
    }

    @Test fun swapsReversedAndLimitsMaximum() {
        assertEquals(Bounds(10_000, 20_000), ClipBounds.clamp(20_000, 10_000, 60_000))
        assertEquals(ClipBounds.MAX_MS, ClipBounds.clamp(0, 900_000, 1_000_000).durationMs)
    }

    @Test fun doesNotCutWords() {
        val words = listOf(Word("привет", 4800, 5400), Word("мир", 14_800, 15_300))
        val b = ClipBounds.snapToWords(Bounds(5000, 15_000), words, 60_000)
        assertEquals(Bounds(4650, 15_450), b)
    }

    @Test fun extendsToTheEndOfThePhrase() {
        val words = listOf(Word("это", 9800, 10_100), Word("конец", 10_300, 10_900), Word("шутки", 11_000, 11_600), Word("дальше", 14_000, 14_500))
        assertEquals(11_750, ClipBounds.extendToPause(Bounds(2000, 10_000), words, 60_000).endMs)
    }

    @Test fun windowAroundPeakStaysInVideo() {
        val a = ClipBounds.aroundPeak(1000, 30_000, 100_000)
        assertEquals(Bounds(0, 30_000), a)
        val z = ClipBounds.aroundPeak(99_000, 30_000, 100_000)
        assertEquals(100_000, z.endMs)
        assertTrue(z.durationMs == 30_000L)
    }
}
