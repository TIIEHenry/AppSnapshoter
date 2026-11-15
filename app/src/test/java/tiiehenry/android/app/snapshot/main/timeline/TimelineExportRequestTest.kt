package tiiehenry.android.app.snapshot.main.timeline
// 验收：AS-12.4。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineExportRequestTest {
    @Test
    fun `take returns the staged request once`() {
        val holder = TimelineExportRequests()
        val entry = sampleEntry()
        val range = TimeRange(10L, 20L, TimePreset.CUSTOM)
        holder.stage(listOf(entry), range)

        val taken = holder.take()
        assertEquals(listOf(entry), taken?.entries)
        assertEquals(range, taken?.timeRange)
        assertNull(holder.take())
    }

    @Test
    fun `empty request does not start export`() {
        var started = false
        assertFalse(startTimelineExport(null) { started = true })
        assertFalse(started)

        val empty = TimelineExportRequest(emptyList(), TimeRange(1L, 2L))
        assertFalse(startTimelineExport(empty) { started = true })
        assertFalse(started)

        val request = TimelineExportRequest(listOf(sampleEntry()), TimeRange(1L, 2L, TimePreset.TODAY))
        assertTrue(startTimelineExport(request) { pending ->
            started = true
            assertSame(request, pending)
        })
        assertTrue(started)
    }

    private fun sampleEntry() = TimelineEntry(
        key = TimelineEntryKey("g1", "com.test.app", 0),
        appLabel = "Test",
        groupName = "g1",
        iconFile = "",
        matchingArchiveNames = listOf("a"),
        matchingArchiveTimes = listOf(1L),
    )
}
