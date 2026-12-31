package com.netflow.predict.data.capture

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class TimeBucketsTest {

    private val india = ZoneId.of("Asia/Kolkata")
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(zone: ZoneId, y: Int, mo: Int, d: Int, h: Int, mi: Int) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `hours start at local wall-clock boundaries in half-hour zones`() {
        val buckets = TimeBuckets(india)
        val t = at(india, 2026, 1, 15, 10, 47)
        assertEquals(at(india, 2026, 1, 15, 10, 0), buckets.hourStart(t))
        // 10:00 IST is 04:30 UTC: the bucket is not aligned to a UTC hour.
        assertEquals(30 * 60_000L, buckets.hourStart(t) % 3_600_000L)
    }

    @Test
    fun `days start at local midnight`() {
        val buckets = TimeBuckets(india)
        val t = at(india, 2026, 1, 15, 0, 10)
        assertEquals(at(india, 2026, 1, 15, 0, 0), buckets.dayStart(t))
        assertEquals(at(india, 2026, 1, 14, 0, 0), buckets.dayStart(t - 20 * 60_000L))
    }

    @Test
    fun `cached buckets are recomputed when time leaves them`() {
        val buckets = TimeBuckets(india)
        val first = at(india, 2026, 1, 15, 10, 5)
        assertEquals(at(india, 2026, 1, 15, 10, 0), buckets.hourStart(first))
        assertEquals(at(india, 2026, 1, 15, 11, 0), buckets.hourStart(first + 60 * 60_000L))
        assertEquals(at(india, 2026, 1, 15, 10, 0), buckets.hourStart(first))
    }

    @Test
    fun `days ago follow the calendar across daylight saving changes`() {
        // Europe/Berlin switched to summer time on 2026-03-29: that day has 23 hours.
        val now = at(berlin, 2026, 3, 30, 12, 0)
        assertEquals(at(berlin, 2026, 3, 30, 0, 0), TimeBuckets.dayStart(now, berlin))
        assertEquals(at(berlin, 2026, 3, 29, 0, 0), TimeBuckets.dayStart(now, berlin, daysAgo = 1))
        assertEquals(at(berlin, 2026, 3, 28, 0, 0), TimeBuckets.dayStart(now, berlin, daysAgo = 2))
        assertEquals(at(berlin, 2026, 3, 31, 0, 0), TimeBuckets.nextDayStart(now, berlin))
        assertEquals(23 * 3_600_000L, at(berlin, 2026, 3, 30, 0, 0) - at(berlin, 2026, 3, 29, 0, 0))
    }

    @Test
    fun `hours ago count real elapsed hours`() {
        val now = at(india, 2026, 1, 15, 10, 47)
        assertEquals(at(india, 2026, 1, 14, 11, 0), TimeBuckets.hourStart(now, india, hoursAgo = 23))
        assertEquals(at(india, 2026, 1, 15, 11, 0), TimeBuckets.hourStart(now, india, hoursAgo = -1))
    }
}
