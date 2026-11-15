package tiiehenry.android.app.snapshot.main.timeline
// 验收：AS-24.3。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class TimelineEffectiveRangeTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `today rolls to the injected local date and stays put on the same day`() {
        val stored = dayRange(LocalDate.of(2026, 11, 6), LocalDate.of(2026, 11, 7), TimePreset.TODAY)

        assertEquals(stored, effectiveQueryRange(stored, at(2026, 11, 6, 23, 59), zone))
        assertEquals(
            dayRange(LocalDate.of(2026, 11, 7), LocalDate.of(2026, 11, 8), TimePreset.TODAY),
            effectiveQueryRange(stored, at(2026, 11, 7, 0, 30), zone),
        )
    }

    @Test
    fun `yesterday rolls the same way`() {
        val stored = dayRange(LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 6), TimePreset.YESTERDAY)

        assertEquals(stored, effectiveQueryRange(stored, at(2026, 11, 6, 23, 59), zone))
        assertEquals(
            dayRange(LocalDate.of(2026, 11, 6), LocalDate.of(2026, 11, 7), TimePreset.YESTERDAY),
            effectiveQueryRange(stored, at(2026, 11, 7, 0, 30), zone),
        )
    }

    @Test
    fun `custom range is returned unchanged`() {
        val stored = dayRange(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 4), TimePreset.CUSTOM)
        assertSame(stored, effectiveQueryRange(stored, at(2026, 11, 7, 0, 30), zone))
    }

    @Test
    fun `last 7 days ends at the injected instant`() {
        val now = at(2026, 11, 7, 0, 30)
        val stored = TimeRange(1L, 2L, TimePreset.LAST_7_DAYS)
        val effective = effectiveQueryRange(stored, now, zone)

        assertEquals(TimePreset.LAST_7_DAYS, effective.preset)
        assertEquals(now.toEpochMilli(), effective.endTimeExclusive)
        assertEquals(now.toEpochMilli() - 7L * 24 * 60 * 60 * 1000, effective.startTime)
    }

    @Test
    fun `foreground requery waits for a new local date`() {
        val nov6 = LocalDate.of(2026, 11, 6)
        val nov7 = LocalDate.of(2026, 11, 7)
        assertFalse(timelineQueryDateChanged(null, nov7))
        assertFalse(timelineQueryDateChanged(nov6, nov6))
        assertTrue(timelineQueryDateChanged(nov6, nov7))
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Instant =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant()

    private fun dayRange(start: LocalDate, endExclusive: LocalDate, preset: TimePreset) = TimeRange(
        startTime = start.atStartOfDay(zone).toInstant().toEpochMilli(),
        endTimeExclusive = endExclusive.atStartOfDay(zone).toInstant().toEpochMilli(),
        preset = preset,
    )
}
