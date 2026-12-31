package com.netflow.predict.data.capture

import com.netflow.predict.data.policy.BlockRule
import com.netflow.predict.engine.dpi.PiiType
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrivacyDetectorTest {

    private val mb = DetectorConfig.MB
    private val kb = DetectorConfig.KB
    private val minute = DetectorConfig.MINUTE
    private val day = 1_700_000_000_000L
    private val t0 = day + 10 * 60 * minute

    private val app = AlertApp(appId = 7, label = "Example")
    private val other = AlertApp(appId = 8, label = "Other")

    private val cdn = Destination("cdn.example.net", DomainCategory.CDN, "Akamai", null, trusted = false)
    private val unknown = Destination("upload.example.org", DomainCategory.UNKNOWN, null, null, trusted = false)
    private val tracker = Destination("t.tracker.com", DomainCategory.ANALYTICS, "TrackCo", "Track SDK", trusted = false)
    private val ai = Destination("api.openai.com", DomainCategory.AI, "OpenAI", "ChatGPT API", trusted = false)
    private val trusted = Destination("backup.example.com", DomainCategory.UNKNOWN, null, null, trusted = true)

    private lateinit var detector: PrivacyDetector

    @Before
    fun setUp() {
        detector = PrivacyDetector(DetectorConfig(uploadThresholdBytes = 5 * mb))
    }

    private fun upload(time: Long, bytes: Long, destination: Destination, screenOn: Boolean = true, who: AlertApp = app, connection: Long = 1) =
        detector.onUpload(time, who, connection, bytes, destination, screenOn)

    private fun alerts(now: Long, type: AlertType? = null) =
        detector.evaluate(now, day).alerts.filter { type == null || it.type == type }

    // ── Large uploads ────────────────────────────────────────────────────────

    @Test
    fun `upload below the threshold raises nothing`() {
        upload(t0, 4 * mb, cdn)
        assertTrue(alerts(t0).isEmpty())
    }

    @Test
    fun `upload above the threshold within five minutes raises one large-upload alert`() {
        upload(t0, 3 * mb, cdn, connection = 1)
        upload(t0 + minute, 3 * mb, cdn, connection = 2)
        val result = detector.evaluate(t0 + minute, day)
        val large = result.alerts.single { it.type == AlertType.LARGE_UPLOAD }
        assertEquals(Severity.MEDIUM, large.severity)
        assertEquals("LARGE_UPLOAD:7:$day", large.dedupeKey)
        assertFalse(large.notify)
        assertTrue(large.description.contains("cdn.example.net"))
        assertEquals(setOf(1L, 2L), result.largeUploadConnections)
    }

    @Test
    fun `bytes older than the window do not count`() {
        upload(t0, 3 * mb, cdn)
        upload(t0 + 6 * minute, 3 * mb, cdn)
        assertTrue(alerts(t0 + 6 * minute, AlertType.LARGE_UPLOAD).isEmpty())
    }

    @Test
    fun `uploads to unknown destinations are high severity and notify`() {
        upload(t0, 6 * mb, unknown)
        val large = alerts(t0, AlertType.LARGE_UPLOAD).single()
        assertEquals(Severity.HIGH, large.severity)
        assertTrue(large.notify)
    }

    @Test
    fun `screen-off uploads are high severity`() {
        upload(t0, 6 * mb, cdn, screenOn = false)
        assertEquals(Severity.HIGH, alerts(t0, AlertType.LARGE_UPLOAD).single().severity)
    }

    @Test
    fun `cool-down suppresses a second burst and the next one updates the daily alert`() {
        upload(t0, 6 * mb, cdn)
        assertEquals(1, alerts(t0, AlertType.LARGE_UPLOAD).size)
        upload(t0 + 5 * minute, 6 * mb, cdn)
        assertTrue(alerts(t0 + 5 * minute, AlertType.LARGE_UPLOAD).isEmpty())
        upload(t0 + 16 * minute, 6 * mb, cdn)
        val update = alerts(t0 + 16 * minute, AlertType.LARGE_UPLOAD).single()
        assertEquals("LARGE_UPLOAD:7:$day", update.dedupeKey)
        assertEquals(AlertWriteMode.UPSERT, update.mode)
        assertTrue(update.description.contains("2 large uploads"))
        assertFalse(update.notify)
    }

    @Test
    fun `apps are evaluated independently`() {
        upload(t0, 3 * mb, cdn, who = app)
        upload(t0, 3 * mb, cdn, who = other)
        assertTrue(alerts(t0, AlertType.LARGE_UPLOAD).isEmpty())
    }

    @Test
    fun `trusted destinations never raise upload alerts`() {
        upload(t0, 50 * mb, trusted, screenOn = false)
        assertTrue(alerts(t0).isEmpty())
    }

    // ── Background uploads ───────────────────────────────────────────────────

    @Test
    fun `one megabyte sent with the screen off raises a background-upload alert`() {
        upload(t0, 600 * kb, cdn, screenOn = false)
        upload(t0 + minute, 600 * kb, cdn, screenOn = false)
        val background = alerts(t0 + minute, AlertType.BACKGROUND_UPLOAD).single()
        assertEquals(Severity.MEDIUM, background.severity)
        assertFalse(background.notify)
    }

    @Test
    fun `screen-on uploads do not count as background`() {
        upload(t0, 2 * mb, cdn, screenOn = true)
        assertTrue(alerts(t0, AlertType.BACKGROUND_UPLOAD).isEmpty())
    }

    @Test
    fun `a large upload alert replaces the background alert for the same burst`() {
        upload(t0, 6 * mb, cdn, screenOn = false)
        val result = alerts(t0)
        assertEquals(listOf(AlertType.LARGE_UPLOAD), result.map { it.type })
    }

    // ── AI uploads ───────────────────────────────────────────────────────────

    @Test
    fun `uploads to an AI service above 256 KB raise a medium alert naming the service`() {
        upload(t0, 300 * kb, ai)
        val alert = alerts(t0, AlertType.AI_UPLOAD).single()
        assertEquals(Severity.MEDIUM, alert.severity)
        assertTrue(alert.notify)
        assertTrue(alert.title.contains("ChatGPT API"))
        assertTrue(alert.description.contains("OpenAI"))
    }

    @Test
    fun `small AI uploads do not alert`() {
        upload(t0, 100 * kb, ai)
        assertTrue(alerts(t0, AlertType.AI_UPLOAD).isEmpty())
    }

    // ── Personal data ────────────────────────────────────────────────────────

    @Test
    fun `personal data raises a high alert that lists the types once per host and day`() {
        detector.onPersonalData(t0, day, app, 42, unknown, listOf(PiiType.EMAIL))
        val first = alerts(t0, AlertType.PII_LEAK).single()
        assertEquals(Severity.HIGH, first.severity)
        assertTrue(first.notify)
        assertEquals(42L, first.connectionId)
        assertTrue(first.description.contains("email address"))

        detector.onPersonalData(t0 + minute, day, app, 43, unknown, listOf(PiiType.EMAIL))
        assertTrue(alerts(t0 + 2 * minute, AlertType.PII_LEAK).isEmpty())

        detector.onPersonalData(t0 + 3 * minute, day, app, 44, unknown, listOf(PiiType.LOCATION))
        val update = alerts(t0 + 3 * minute, AlertType.PII_LEAK).single()
        assertEquals(first.dedupeKey, update.dedupeKey)
        assertFalse(update.notify)
        assertTrue(update.description.contains("email address and location"))
    }

    @Test
    fun `personal data sent to a trusted domain is ignored`() {
        detector.onPersonalData(t0, day, app, 1, trusted, listOf(PiiType.EMAIL))
        assertTrue(alerts(t0).isEmpty())
    }

    // ── Once-per-day alerts ──────────────────────────────────────────────────

    @Test
    fun `cleartext alerts once per app and host per day`() {
        detector.onConnection(t0, day, app, 1, unknown, cleartext = true, dnsBypass = false)
        detector.onConnection(t0 + 1, day, app, 2, unknown, cleartext = true, dnsBypass = false)
        detector.onConnection(t0 + 2, day, app, 3, cdn, cleartext = true, dnsBypass = false)
        val cleartext = alerts(t0 + 2, AlertType.CLEARTEXT_TRAFFIC)
        assertEquals(2, cleartext.size)
        assertTrue(cleartext.all { it.severity == Severity.LOW && it.mode == AlertWriteMode.INSERT_ONLY })

        val nextDay = day + 24 * 60 * minute
        detector.onConnection(nextDay + 1, nextDay, app, 4, unknown, cleartext = true, dnsBypass = false)
        assertEquals(1, detector.evaluate(nextDay + 1, nextDay).alerts.count { it.type == AlertType.CLEARTEXT_TRAFFIC })
    }

    @Test
    fun `dns bypass alerts once per app per day`() {
        detector.onDnsBypass(t0, day, app, "8.8.8.8")
        detector.onDnsBypass(t0 + 1, day, app, "1.1.1.1")
        val bypass = alerts(t0 + 1, AlertType.DNS_BYPASS).single()
        assertEquals(Severity.LOW, bypass.severity)
        assertEquals("DNS_BYPASS:7:$day", bypass.dedupeKey)
    }

    @Test
    fun `tracker digest needs five distinct tracker domains`() {
        (1..4).forEach { i ->
            detector.onConnection(t0, day, app, i.toLong(), tracker.copy(name = "t$i.tracker.com"), cleartext = false, dnsBypass = false)
        }
        assertTrue(alerts(t0, AlertType.TRACKER_ACTIVITY).isEmpty())
        detector.onConnection(t0, day, app, 5, tracker.copy(name = "t5.tracker.com"), cleartext = false, dnsBypass = false)
        val digest = alerts(t0, AlertType.TRACKER_ACTIVITY).single()
        assertEquals(Severity.INFO, digest.severity)
        assertTrue(digest.title.contains("5 tracker domains"))
        assertTrue(digest.description.contains("Track SDK (TrackCo)"))
    }

    @Test
    fun `trusted trackers are not counted`() {
        (1..6).forEach { i ->
            detector.onConnection(t0, day, app, i.toLong(), tracker.copy(name = "t$i.tracker.com", trusted = true), cleartext = false, dnsBypass = false)
        }
        assertTrue(alerts(t0).isEmpty())
    }

    @Test
    fun `blocked connections are aggregated into one informational alert`() {
        detector.onBlocked(t0, day, app, BlockRule.TRACKER_BLOCKED, isLookup = false)
        detector.onBlocked(t0, day, app, BlockRule.TRACKER_BLOCKED, isLookup = false)
        detector.onBlocked(t0, day, app, BlockRule.DOMAIN_BLOCKED, isLookup = true)
        val blocked = alerts(t0, AlertType.BLOCKED).single()
        assertEquals(Severity.INFO, blocked.severity)
        assertTrue(blocked.title.contains("2 connections and 1 DNS lookup"))
        assertTrue(blocked.description.contains("block trackers"))

        detector.onBlocked(t0 + 10, day, app, BlockRule.TRACKER_BLOCKED, isLookup = false)
        assertTrue("updates are throttled", alerts(t0 + 10, AlertType.BLOCKED).isEmpty())
        assertTrue(alerts(t0 + 2 * minute, AlertType.BLOCKED).single().title.contains("3 connections"))
    }
}
