package tiiehenry.android.app.snapshot.ui.widget
// 验收：AS-69.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextHighlightTest {

    @Test
    fun `blank query yields no ranges`() {
        assertTrue(TextHighlight.matchRanges("WeChat", "").isEmpty())
        assertTrue(TextHighlight.matchRanges("WeChat", "   ").isEmpty())
    }

    @Test
    fun `match is case insensitive and can repeat`() {
        assertEquals(listOf(0 until 6), TextHighlight.matchRanges("WeChat", "wechat"))
        assertEquals(
            listOf(0 until 2, 4 until 6),
            TextHighlight.matchRanges("abXXab", "AB"),
        )
    }

    @Test
    fun `no match yields empty`() {
        assertTrue(TextHighlight.matchRanges("Work", "play").isEmpty())
    }

    @Test
    fun `ranges stay on the original text when case mapping would change length`() {
        val cases = listOf(
            Triple("İşCep", "cep", listOf(2 until 5)),
            Triple("İstanbul Kart", "kart", listOf(9 until 13)),
            Triple("İş", "ş", listOf(1 until 2)),
            Triple("İşCep", "iş", listOf(0 until 2)),
        )
        for ((text, query, expected) in cases) {
            val ranges = TextHighlight.matchRanges(text, query)
            assertEquals(text, expected, ranges)
            for (range in ranges) {
                assertTrue(range.last < text.length)
                assertEquals(query.length, range.last - range.first + 1)
                assertTrue(
                    text.substring(range.first, range.last + 1).equals(query, ignoreCase = true),
                )
            }
        }
    }
}
