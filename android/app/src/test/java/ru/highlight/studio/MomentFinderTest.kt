package ru.highlight.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.highlight.studio.core.Bounds
import ru.highlight.studio.core.FoundMoment
import ru.highlight.studio.core.MomentFinder
import ru.highlight.studio.core.SearchStyle
import ru.highlight.studio.core.SignalSecond
import ru.highlight.studio.core.Word

class MomentFinderTest {
    private fun quiet(n: Int) = MutableList(n) { SignalSecond(rmsDb = -35f, peakDb = -25f) }

    @Test fun findsRealLoudSpike() {
        val s = quiet(600)
        for (i in 300..303) s[i] = SignalSecond(rmsDb = -8f, peakDb = -1f)
        val found = MomentFinder.find(s, emptyList(), 600_000, SearchStyle.REACTIONS, 30_000, 5)
        val best = found.first().bounds
        assertTrue(best.startMs <= 300_000 && best.endMs >= 303_000)
        assertTrue(found.first().reason.contains("5:0"))
    }

    @Test fun funnyStyleUsesLaughterWords() {
        val words = listOf(Word("обычно", 50_000, 50_400), Word("хахаха", 200_000, 201_000))
        val found = MomentFinder.find(quiet(400), words, 400_000, SearchStyle.FUNNY, 20_000, 3)
        assertTrue(found.first().bounds.let { 200_000 in it.startMs..it.endMs })
        assertTrue(found.first().reason.contains("мех"))
    }

    @Test fun resultsDoNotOverlapStrongly() {
        val s = quiet(600)
        for (i in listOf(100, 103, 106, 300, 500)) s[i] = SignalSecond(rmsDb = -6f, peakDb = 0f)
        val found = MomentFinder.find(s, emptyList(), 600_000, SearchStyle.MIXED, 30_000, 10)
        for (a in found) for (b in found) if (a !== b) assertTrue(MomentFinder.overlapRatio(a.bounds, b.bounds) <= 0.3f)
        assertEquals(found.map { it.score }.sortedDescending(), found.map { it.score })
    }

    @Test fun flatSignalProducesNoFakeMoments() {
        assertTrue(MomentFinder.find(quiet(300), emptyList(), 300_000, SearchStyle.REACTIONS).isEmpty())
    }

    @Test fun dedupeKeepsBestOfOverlapping() {
        fun m(a: Long, b: Long, score: Float) = FoundMoment(Bounds(a, b), score, "$score", "")
        val out = MomentFinder.dedupe(listOf(m(0, 30_000, 1f), m(5000, 35_000, 3f), m(60_000, 90_000, 2f)))
        assertEquals(listOf(3f, 2f), out.map { it.score })
    }
}
