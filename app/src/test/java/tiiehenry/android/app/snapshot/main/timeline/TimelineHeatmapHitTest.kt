package tiiehenry.android.app.snapshot.main.timeline
// 验收：AS-71.1。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelineHeatmapHitTest {
    private val cellSize = 24f
    private val cellGap = 3f
    private val paddingLeft = 10

    @Test
    fun `coordinate inside a cell maps to that cell`() {
        val slot = cellSize + cellGap
        assertEquals(0, index(paddingLeft.toFloat()))
        assertEquals(0, index(paddingLeft + cellSize / 2))
        assertEquals(1, index(paddingLeft + slot + 4f))
        assertEquals(3, index(paddingLeft + 3 * slot + 1f))
    }

    @Test
    fun `left of the first cell and right of the last slot are empty`() {
        val slot = cellSize + cellGap
        assertNull(index(paddingLeft - 0.1f))
        assertNull(index(-5f))
        assertNull(index(paddingLeft + 4 * slot))
        assertNull(index(paddingLeft + 4 * slot + 20f))
        assertNull(heatmapDayIndex(0f, 0, cellSize, cellGap, 0))
    }

    private fun index(x: Float, dayCount: Int = 4): Int? =
        heatmapDayIndex(x, paddingLeft, cellSize, cellGap, dayCount)
}
