package com.netflow.predict.worker

import com.netflow.predict.data.capture.TextFormat
import com.netflow.predict.ui.state.RiskLevel
import java.util.Locale
import kotlin.math.roundToInt

// ═════════════════════════════════════════════════════════════════════════════
//  Heuristic privacy-risk scoring (no trained model): each app's 7-day aggregates are
//  turned into a 0–100 score with human-readable reasons. Pure and unit-tested.
// ═════════════════════════════════════════════════════════════════════════════

/** Bytes an app sent to one AI service. */
data class AiUpload(val service: String, val bytes: Long)

/** What the scorer knows about one app (7-day window unless stated otherwise). */
data class AppRiskInput(
    val appId: Long,
    val label: String,
    val connections: Int,
    val trackerConnections: Int,
    val cleartextConnections: Int,
    val bytesOut: Long,
    val bytesOutScreenOff: Long,
    val aiUploads: List<AiUpload>,
    /** Cleartext requests that carried personal data. */
    val piiRequests: Int,
    /** Domains contacted today that the app never contacted before. */
    val newDomainsToday: Int,
    /** True when the app has been seen long enough for "new domain" counts to mean something. */
    val establishedApp: Boolean,
    /** Bytes sent in the last 24 hours. */
    val uploadLast24h: Long,
    /** Average bytes sent per active day before the last 24 hours. */
    val baselineDailyUpload: Long,
    /** Days with traffic in the baseline. */
    val baselineDays: Int,
)

/** Reasons that crossed an alerting threshold, for the worker's alerts. */
enum class RiskSignal { NEW_DOMAIN_BURST, DATA_SPIKE }

data class AppRiskResult(
    val appId: Long,
    val score: Int,
    val level: RiskLevel,
    val reasons: List<String>,
    val signals: Set<RiskSignal>,
)

data class DeviceRisk(
    val score: Int,
    val level: RiskLevel,
    val headline: String,
    val appsAtRisk: Int,
)

object RiskScorer {
    private const val MB = 1_024L * 1_024L
    private const val KB = 1_024L

    const val NEW_DOMAIN_BURST = 20
    const val SPIKE_MIN_BYTES = 20 * MB
    const val SPIKE_FACTOR = 4.0
    const val MIN_BASELINE_DAYS = 3

    fun levelFor(score: Int): RiskLevel = when {
        score >= 60 -> RiskLevel.HIGH
        score >= 30 -> RiskLevel.MEDIUM
        else -> RiskLevel.LOW
    }

    fun score(input: AppRiskInput): AppRiskResult {
        if (input.connections == 0 && input.bytesOut == 0L) {
            return AppRiskResult(input.appId, score = 0, level = RiskLevel.UNKNOWN, reasons = emptyList(), signals = emptySet())
        }
        var points = 0
        val reasons = ArrayList<Pair<Int, String>>()
        val signals = HashSet<RiskSignal>()
        fun add(value: Int, reason: String) {
            points += value
            reasons += value to reason
        }

        if (input.piiRequests > 0) {
            add(45, "Sent personal data without encryption (${plural(input.piiRequests, "request")})")
        }

        val aiBytes = input.aiUploads.sumOf { it.bytes }
        if (aiBytes >= 256 * KB) {
            val top = input.aiUploads.maxByOrNull { it.bytes }?.service ?: "an AI service"
            add(if (aiBytes >= MB) 25 else 15, "Sent ${TextFormat.bytes(aiBytes)} to $top")
        }

        if (input.connections >= 20) {
            val share = input.trackerConnections.toDouble() / input.connections
            val value = when {
                share >= 0.5 -> 20
                share >= 0.25 -> 12
                share >= 0.10 -> 5
                else -> 0
            }
            if (value > 0) add(value, "${percent(share)} of its connections go to ad and analytics trackers")
        }

        if (input.cleartextConnections > 0) {
            add(
                if (input.cleartextConnections >= 20) 15 else 10,
                "Uses unencrypted connections (${plural(input.cleartextConnections, "connection")})",
            )
        }

        if (input.bytesOut >= 5 * MB) {
            val share = input.bytesOutScreenOff.toDouble() / input.bytesOut
            val value = when {
                share >= 0.5 -> 15
                share >= 0.25 -> 8
                else -> 0
            }
            if (value > 0) add(value, "${percent(share)} of its uploads happen while the screen is off")
        }

        if (input.establishedApp && input.newDomainsToday >= NEW_DOMAIN_BURST) {
            add(10, "Contacted ${input.newDomainsToday} new domains today")
            signals += RiskSignal.NEW_DOMAIN_BURST
        }

        if (isSpike(input)) {
            val factor = input.uploadLast24h.toDouble() / input.baselineDailyUpload
            add(15, "Uploaded ${String.format(Locale.US, "%.1f", factor)}× its usual daily amount in the last 24 hours")
            signals += RiskSignal.DATA_SPIKE
        }

        val score = points.coerceIn(0, 100)
        return AppRiskResult(
            appId = input.appId,
            score = score,
            level = levelFor(score),
            reasons = reasons.sortedByDescending { it.first }.map { it.second },
            signals = signals,
        )
    }

    fun isSpike(input: AppRiskInput): Boolean =
        input.baselineDays >= MIN_BASELINE_DAYS && input.baselineDailyUpload > 0 &&
            input.uploadLast24h >= SPIKE_MIN_BYTES &&
            input.uploadLast24h >= input.baselineDailyUpload * SPIKE_FACTOR

    /**
     * Device risk: dominated by the riskiest app, raised a little when several apps are risky.
     * [labels] maps app ids to names for the headline.
     */
    fun summarize(results: List<AppRiskResult>, labels: Map<Long, String>): DeviceRisk {
        val assessed = results.filter { it.level != RiskLevel.UNKNOWN }
        if (assessed.isEmpty()) {
            return DeviceRisk(
                score = 0,
                level = RiskLevel.UNKNOWN,
                headline = "Not enough traffic yet. Keep monitoring on to build your privacy picture.",
                appsAtRisk = 0,
            )
        }
        val top = assessed.sortedByDescending { it.score }
        val topThree = top.take(3)
        val score = (top[0].score * 0.7 + topThree.map { it.score }.average() * 0.3).roundToInt().coerceIn(0, 100)
        val atRisk = top.filter { it.level == RiskLevel.HIGH || it.level == RiskLevel.MEDIUM }
        val headline = when {
            atRisk.isEmpty() -> "No significant privacy risks in the last 7 days."
            else -> {
                val worst = atRisk[0]
                val name = labels[worst.appId] ?: "An app"
                val reason = worst.reasons.firstOrNull()?.replaceFirstChar { it.lowercase() }
                val lead = if (atRisk.size == 1) "1 app needs attention" else "${atRisk.size} apps need attention"
                when {
                    reason == null -> "$lead, led by $name."
                    startsWithVerb(reason) -> "$lead: $name $reason."
                    else -> "$lead: for $name, $reason."
                }
            }
        }
        return DeviceRisk(score = score, level = levelFor(score), headline = headline, appsAtRisk = atRisk.size)
    }

    /** Reasons that read as a predicate after the app name ("sent …", "uses …"). */
    private fun startsWithVerb(reason: String): Boolean =
        listOf("sent ", "uses ", "contacted ", "uploaded ").any(reason::startsWith)

    private fun percent(share: Double): String = "${(share * 100).roundToInt()}%"

    private fun plural(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"
}
