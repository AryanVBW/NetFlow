package com.netflow.predict.ui.components

import android.content.Context
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.netflow.predict.R
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ═════════════════════════════════════════════════════════════════════════════
//  Formatting helpers for bytes, rates, counts, times and durations.
//  Units come from string resources so they can be localised (e.g. "Mo" in French).
//  Byte units are decimal (1 KB = 1 000 B), matching Android's own data-usage screens.
// ═════════════════════════════════════════════════════════════════════════════

// ── Bytes and rates ──────────────────────────────────────────────────────────

private const val BytesPerUnit = 1_000.0

/** Values at or above this are shown in the next unit (999.5 KB → 1.0 MB). */
private const val NextUnitThreshold = 999.5

/** Below this a value keeps one decimal (9.4 MB); above it none (12 MB). */
private const val DecimalThreshold = 9.95

@StringRes
private val ByteUnitResources = intArrayOf(
    R.string.format_bytes_b,
    R.string.format_bytes_kb,
    R.string.format_bytes_mb,
    R.string.format_bytes_gb,
    R.string.format_bytes_tb,
)

/** A byte count split into a display number and an index into the B/KB/MB/GB/TB units. */
data class ByteAmount(val number: String, val unitIndex: Int)

/** Splits [bytes] into a locale-formatted number and its decimal unit. Negative values count as zero. */
fun splitBytes(bytes: Long, locale: Locale = Locale.getDefault()): ByteAmount {
    val safe = bytes.coerceAtLeast(0)
    if (safe < BytesPerUnit) return ByteAmount(number = safe.toString(), unitIndex = 0)
    var value = safe.toDouble()
    var unit = 0
    while (value >= NextUnitThreshold && unit < ByteUnitResources.lastIndex) {
        value /= BytesPerUnit
        unit++
    }
    val pattern = if (value < DecimalThreshold) "%.1f" else "%.0f"
    return ByteAmount(number = String.format(locale, pattern, value), unitIndex = unit)
}

/** "0 B", "512 B", "1.2 KB", "34 MB", "1.5 GB". */
@Composable
@ReadOnlyComposable
fun formatBytes(bytes: Long): String {
    val amount = splitBytes(bytes, currentLocale())
    return stringResource(ByteUnitResources[amount.unitIndex], amount.number)
}

/** Transfer rate in bytes per second: "1.2 MB/s". */
@Composable
@ReadOnlyComposable
fun formatRate(bytesPerSecond: Long): String =
    stringResource(R.string.format_rate, formatBytes(bytesPerSecond))

// ── Endpoints ────────────────────────────────────────────────────────────────

/** "93.184.215.14:443", or "[2606:2800:21f::1]:443" for IPv6. */
@Composable
@ReadOnlyComposable
fun formatEndpoint(ip: String, port: Int): String =
    if (':' in ip) stringResource(R.string.common_ipv6_port, ip, port) else stringResource(R.string.common_ip_port, ip, port)

// ── Counts ───────────────────────────────────────────────────────────────────

/** Integer with locale grouping: "12,345". */
@Composable
@ReadOnlyComposable
fun formatCount(count: Long): String = NumberFormat.getIntegerInstance(currentLocale()).format(count)

/** Integer with locale grouping: "12,345". */
@Composable
@ReadOnlyComposable
fun formatCount(count: Int): String = formatCount(count.toLong())

/** Plural phrase with a locale-formatted count: "1 connection", "1,204 connections". */
@Composable
fun pluralString(@PluralsRes id: Int, count: Int): String = pluralStringResource(id, count, formatCount(count))

// ── Durations ────────────────────────────────────────────────────────────────

private const val MillisPerSecond = 1_000L
private const val SecondsPerMinute = 60L
private const val SecondsPerHour = 3_600L
private const val SecondsPerDay = 86_400L

/** Running clock for live uptime: "4:05" or "1:02:03". */
fun formatElapsed(seconds: Long): String = DateUtils.formatElapsedTime(seconds.coerceAtLeast(0))

/** Human duration: "850 ms", "12 s", "3 min 05 s", "2 h 14 min", "3 d 4 h". */
@Composable
@ReadOnlyComposable
fun formatDuration(millis: Long): String {
    val safe = millis.coerceAtLeast(0)
    if (safe < MillisPerSecond) return stringResource(R.string.format_duration_ms, safe)
    val totalSeconds = safe / MillisPerSecond
    return when {
        totalSeconds < SecondsPerMinute -> stringResource(R.string.format_duration_s, totalSeconds)
        totalSeconds < SecondsPerHour -> stringResource(
            R.string.format_duration_min_s,
            totalSeconds / SecondsPerMinute,
            totalSeconds % SecondsPerMinute,
        )
        totalSeconds < SecondsPerDay -> stringResource(
            R.string.format_duration_h_min,
            totalSeconds / SecondsPerHour,
            (totalSeconds % SecondsPerHour) / SecondsPerMinute,
        )
        else -> stringResource(
            R.string.format_duration_d_h,
            totalSeconds / SecondsPerDay,
            (totalSeconds % SecondsPerDay) / SecondsPerHour,
        )
    }
}

// ── Times ────────────────────────────────────────────────────────────────────

private const val RelativeThresholdMs = 7 * DateUtils.DAY_IN_MILLIS

/**
 * "Just now", "5 min. ago", "3 hr. ago", "Yesterday", or a date for anything older than a week.
 * [now] should come from [LocalNow] so lists refresh together.
 */
@Composable
@ReadOnlyComposable
fun formatRelativeTime(timestamp: Long, now: Long): String {
    val delta = now - timestamp
    return when {
        delta < DateUtils.MINUTE_IN_MILLIS -> stringResource(R.string.format_just_now)
        delta < RelativeThresholdMs -> DateUtils.getRelativeTimeSpanString(
            timestamp,
            now,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
        else -> formatDate(LocalContext.current, timestamp)
    }
}

/** Compact timestamp for list rows: the time for today ("14:32"), else the date ("3 Mar"). */
@Composable
@ReadOnlyComposable
fun formatListTime(timestamp: Long): String {
    val context = LocalContext.current
    return if (DateUtils.isToday(timestamp)) {
        DateFormat.getTimeFormat(context).format(Date(timestamp))
    } else {
        DateUtils.formatDateTime(
            context,
            timestamp,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR,
        )
    }
}

/** Full date and time with seconds, honouring the 12/24-hour setting: "3 Mar 2026, 14:32:05". */
@Composable
@ReadOnlyComposable
fun formatDateTimeSeconds(timestamp: Long): String {
    val context = LocalContext.current
    val locale = currentLocale()
    val skeleton = if (DateFormat.is24HourFormat(context)) "yMMMdHms" else "yMMMdhmsa"
    val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
    return SimpleDateFormat(pattern, locale).format(Date(timestamp))
}

/** Date with year: "3 Mar 2026". */
@Composable
@ReadOnlyComposable
fun formatDate(timestamp: Long): String = formatDate(LocalContext.current, timestamp)

/** Short weekday for chart axes: "Mon". */
@Composable
@ReadOnlyComposable
fun formatWeekday(timestamp: Long): String = DateUtils.formatDateTime(
    LocalContext.current,
    timestamp,
    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY,
)

/** Hour of day for chart axes, honouring the 12/24-hour setting: "14" or "2 PM". */
@Composable
@ReadOnlyComposable
fun formatHour(timestamp: Long): String {
    val context = LocalContext.current
    val locale = currentLocale()
    val skeleton = if (DateFormat.is24HourFormat(context)) "HH" else "ha"
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(Date(timestamp))
}

private fun formatDate(context: Context, timestamp: Long): String = DateUtils.formatDateTime(
    context,
    timestamp,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH,
)

@Composable
@ReadOnlyComposable
private fun currentLocale(): Locale {
    val locales = LocalConfiguration.current.locales
    return if (locales.isEmpty) Locale.getDefault() else locales[0]
}
