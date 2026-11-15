package tiiehenry.android.app.snapshot.main.launch.config

import org.junit.Assert.assertEquals
import org.junit.Test

/** 验收：AS-77.1。 */
class CompressLevelTest {

    @Test
    fun `snap clamps to 1 through 9 then picks the nearer odd and the smaller on a tie`() {
        assertEquals(1, snapCompressLevel(0))
        assertEquals(1, snapCompressLevel(-5))
        assertEquals(1, snapCompressLevel(2))
        assertEquals(3, snapCompressLevel(4))
        assertEquals(5, snapCompressLevel(6))
        assertEquals(7, snapCompressLevel(8))
        assertEquals(9, snapCompressLevel(10))
        assertEquals(9, snapCompressLevel(12))
        assertEquals(9, snapCompressLevel(19))
        listOf(1, 3, 5, 7, 9).forEach { level ->
            assertEquals(level, snapCompressLevel(level))
        }
    }

    @Test
    fun `untouched selection saves the original and a drag saves the slider`() {
        val selection = CompressLevelSelection(12)
        assertEquals(9, selection.sliderLevel)
        assertEquals(12, selection.levelForSave())
        selection.onUserChanged(5)
        assertEquals(5, selection.levelForSave())
    }
}
