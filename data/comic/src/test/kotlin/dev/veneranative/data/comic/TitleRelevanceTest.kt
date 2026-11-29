package dev.veneranative.data.comic

import dev.veneranative.core.model.Chapter
import dev.veneranative.core.model.ChapterKey
import dev.veneranative.core.model.ComicKey
import dev.veneranative.core.model.RemoteChapterId
import dev.veneranative.core.model.RemoteComicId
import dev.veneranative.core.model.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleRelevanceTest {
    @Test fun `traditional and simplified spellings are the same title`() {
        assertEquals(1.0, TitleRelevance.score("海賊王", "海贼王"), 0.0001)
        assertEquals(1.0, TitleRelevance.score("進擊的巨人", "进击的巨人"), 0.0001)
        assertEquals(ComicTitleMatch.Strong, TitleRelevance.classify(TitleRelevance.score("海賊王", "海贼王")))
    }

    @Test fun `punctuation case and full width differences are ignored`() {
        assertEquals("onepiece", TitleRelevance.normalizeTitle("ＯＮＥ　ＰＩＥＣＥ"))
        assertEquals(1.0, TitleRelevance.score("One Piece!", "one piece"), 0.0001)
        assertEquals(1.0, TitleRelevance.score(" 海贼王 ", "《海贼王》"), 0.0001)
    }

    @Test fun `a subtitle or suffix stays strong but not exact`() {
        val score = TitleRelevance.score("海贼王", "海贼王外传")
        assertEquals(ComicTitleMatch.Strong, TitleRelevance.classify(score))
        assertTrue(score < 1.0)
    }

    @Test fun `a translated name with partial character overlap stays possible`() {
        val score = TitleRelevance.score("海贼王", "航海王")
        assertEquals(0.6, score, 0.0001)
        assertEquals(ComicTitleMatch.Possible, TitleRelevance.classify(score))
    }

    @Test fun `zero overlap translations are unrelated`() {
        val score = TitleRelevance.score("篮球少年王", "鸭子的天空")
        assertEquals(0.0, score, 0.0001)
        assertEquals(ComicTitleMatch.Unrelated, TitleRelevance.classify(score))
    }

    @Test fun `an alias can rescue a zero overlap translation`() {
        assertEquals(0.0, TitleRelevance.bestScore("篮球少年王", emptyList(), "鸭子的天空"), 0.0001)
        assertEquals(1.0, TitleRelevance.bestScore("篮球少年王", listOf("鸭子的天空"), "鸭子的天空"), 0.0001)
    }

    @Test fun `a single shared character is not treated as evidence`() {
        assertEquals(0.0, TitleRelevance.score("王", "航海王"), 0.0001)
    }

    @Test fun `aliases split on common separators and drop the primary title`() {
        assertEquals(
            listOf("航海王", "One Piece", "OP"),
            parseComicAliases(" 海贼王 / 航海王 、 One Piece；OP\n", primary = "海贼王"),
        )
    }

    @Test fun `aliases dedupe by normalized form and stop at six`() {
        val aliases = parseComicAliases(
            "航海王, 海賊王, 航海王, a, b, c, d, e, f",
            primary = "海贼王",
        )
        assertEquals(listOf("航海王", "a", "b", "c", "d", "e"), aliases)
    }

    @Test fun `memory key normalizes the primary title`() {
        assertEquals("海贼王", aliasMemoryKey(" 海賊王 "))
        assertNull(aliasMemoryKey("  "))
    }

    @Test fun `chapter summary counts all chapters and picks the highest numbered title`() {
        val chapters = listOf(
            chapter("第1099话 路飞"),
            chapter("第1100话 决战"),
            chapter("番外"),
        )
        assertEquals(ChapterSummary(count = 3, latestTitle = "第1100话 决战"), chapterSummary(chapters))
    }

    @Test fun `chapter summary reports no latest title when nothing is numbered`() {
        val summary = chapterSummary(listOf(chapter("序章"), chapter("尾声")))
        assertEquals(2, summary.count)
        assertNull(summary.latestTitle)
    }

    private val comicKey = ComicKey(SourceId("test"), RemoteComicId("comic"))

    private fun chapter(title: String, index: Int = 0) = Chapter(
        key = ChapterKey(comicKey, RemoteChapterId("c$index$title")),
        title = title,
        index = index,
    )
}
