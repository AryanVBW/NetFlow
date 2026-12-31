package com.netflow.predict.data.capture

import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * Local-time bucket boundaries (epoch ms). Hours and days start at local wall-clock
 * boundaries, which matters for zones with half-hour offsets (e.g. India, UTC+05:30).
 * Caches the last hour and day so the recorder's per-snapshot lookups do not allocate.
 * Not thread-safe: use one instance per thread.
 */
class TimeBuckets(private val zone: ZoneId) {
    private var hourFrom = Long.MAX_VALUE
    private var hourTo = Long.MIN_VALUE
    private var dayFrom = Long.MAX_VALUE
    private var dayTo = Long.MIN_VALUE

    fun hourStart(epochMs: Long): Long {
        if (epochMs in hourFrom until hourTo) return hourFrom
        val start = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone).truncatedTo(ChronoUnit.HOURS)
        hourFrom = start.toInstant().toEpochMilli()
        hourTo = start.plusHours(1).toInstant().toEpochMilli()
        return hourFrom
    }

    fun dayStart(epochMs: Long): Long {
        if (epochMs in dayFrom until dayTo) return dayFrom
        val start = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zone).truncatedTo(ChronoUnit.DAYS)
        dayFrom = start.toInstant().toEpochMilli()
        dayTo = start.plusDays(1).toInstant().toEpochMilli()
        return dayFrom
    }

    companion object {
        /** Start of the local day [daysAgo] days before the day containing [nowMs] (0 = today). */
        fun dayStart(nowMs: Long, zone: ZoneId, daysAgo: Int = 0): Long =
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
                .truncatedTo(ChronoUnit.DAYS)
                .minusDays(daysAgo.toLong())
                .toInstant()
                .toEpochMilli()

        /** Start of the local day after the one containing [nowMs]. */
        fun nextDayStart(nowMs: Long, zone: ZoneId): Long =
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
                .truncatedTo(ChronoUnit.DAYS)
                .plusDays(1)
                .toInstant()
                .toEpochMilli()

        /** Start of the local hour [hoursAgo] hours before the hour containing [nowMs]. */
        fun hourStart(nowMs: Long, zone: ZoneId, hoursAgo: Int = 0): Long =
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(nowMs), zone)
                .truncatedTo(ChronoUnit.HOURS)
                .minusHours(hoursAgo.toLong())
                .toInstant()
                .toEpochMilli()
    }
}
