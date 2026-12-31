package com.netflow.predict.ui.viewmodel

import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.capture.PiiFindingCodec
import com.netflow.predict.data.local.entity.AppEntity
import com.netflow.predict.data.local.entity.ConnectionListRow
import com.netflow.predict.data.local.entity.HourlyBytesRow
import com.netflow.predict.data.local.entity.HttpRequestEntity
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.dpi.PiiFinding
import com.netflow.predict.engine.dpi.PiiType
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class UiMappersTest {

    @Test
    fun `protocol labels name the application protocol`() {
        assertEquals("TLS 1.3", Labels.protocol(AppProtocol.TLS, "1.3", Transport.TCP))
        assertEquals("TLS", Labels.protocol(AppProtocol.TLS, null, Transport.TCP))
        assertEquals("QUIC", Labels.protocol(AppProtocol.QUIC, "1.3", Transport.UDP))
        assertEquals("HTTP", Labels.protocol(AppProtocol.HTTP, null, Transport.TCP))
        assertEquals("DNS", Labels.protocol(AppProtocol.DNS, null, Transport.UDP))
        assertEquals("DoT", Labels.protocol(AppProtocol.DOT, null, Transport.TCP))
        assertEquals("TCP", Labels.protocol(AppProtocol.UNKNOWN, null, Transport.TCP))
        assertEquals("UDP", Labels.protocol(AppProtocol.UNKNOWN, null, Transport.UDP))
    }

    @Test
    fun `network and close reason labels are readable`() {
        assertEquals("Wi-Fi", Labels.network(NetworkType.WIFI))
        assertEquals("Mobile data", Labels.network(NetworkType.CELLULAR))
        assertEquals("Reset by the server", Labels.closeReason("rst_remote"))
        assertEquals("Blocked by your rules", Labels.closeReason("policy"))
        assertEquals("Some new reason", Labels.closeReason("some_new_reason"))
        assertNull(Labels.closeReason(null))
    }

    @Test
    fun `service description joins service and organization`() {
        assertEquals("Firebase Analytics · Google", Labels.serviceDescription("Firebase Analytics", "Google"))
        assertEquals("Google", Labels.serviceDescription(null, "Google"))
        assertEquals("OpenAI", Labels.serviceDescription("OpenAI", "OpenAI"))
        assertNull(Labels.serviceDescription(null, null))
    }

    @Test
    fun `explanations mention the destination and rate severity`() {
        val tracker = Labels.explain(ConnectionFlag.TRACKER, "app-measurement.com", DomainCategory.ANALYTICS, "Firebase Analytics", "Google")
        assertEquals("Analytics tracker", tracker.title)
        assertTrue(tracker.body.contains("app-measurement.com (Firebase Analytics · Google)"))
        assertEquals(Severity.MEDIUM, tracker.severity)
        assertEquals(Severity.HIGH, Labels.explain(ConnectionFlag.PII, "x", DomainCategory.UNKNOWN, null, null).severity)
        ConnectionFlag.entries.forEach { flag ->
            assertTrue(Labels.explain(flag, "host", DomainCategory.UNKNOWN, null, null).body.isNotBlank())
        }
    }

    private fun row(flags: Int, endTime: Long?) = ConnectionListRow(
        id = 5,
        appId = 2,
        uid = 10_100,
        packageName = "com.example",
        appLabel = "Example",
        appIsSystem = false,
        host = "example.com",
        dstIp = "93.184.216.34",
        dstPort = 443,
        transport = Transport.TCP,
        appProtocol = AppProtocol.TLS,
        tlsVersion = "1.2",
        category = DomainCategory.UNKNOWN,
        organization = null,
        startTime = 1_000,
        endTime = endTime,
        bytesOut = 10,
        bytesIn = 20,
        flags = flags,
    )

    @Test
    fun `connection rows map to items without internal flag bits`() {
        val item = row(ConnectionFlags.of(ConnectionFlag.TRACKER) or ConnectionFlags.SYSTEM_APP, endTime = null).toItem(monitoring = true)
        assertEquals(setOf(ConnectionFlag.TRACKER), item.flags)
        assertEquals("TLS 1.2", item.protocolLabel)
        assertEquals("TCP", item.transport)
        assertEquals("Example", item.app?.label)
        assertTrue(item.isActive)
        assertFalse(row(0, endTime = null).toItem(monitoring = false).isActive)
        assertFalse(row(0, endTime = 2_000).toItem(monitoring = true).isActive)
    }

    @Test
    fun `http requests decode redacted findings with labels`() {
        val item = HttpRequestEntity(
            id = 1,
            connectionId = 5,
            appId = 2,
            timestamp = 3,
            method = "GET",
            host = "example.com",
            path = "/?email=•••",
            userAgent = null,
            contentType = null,
            contentLength = null,
            findingCount = 1,
            findings = PiiFindingCodec.encode(listOf(PiiFinding(PiiType.EMAIL, "query parameter 'email'", "a•••@e•••.com"))),
        ).toItem()
        assertEquals("Email address", item.findings.single().type)
        assertEquals("a•••@e•••.com", item.findings.single().sample)
    }

    @Test
    fun `apps without an assessment have no risk card`() {
        val app = AppEntity(uid = 1, packageName = "p", label = "P", isSystem = false, firstSeen = 0, lastSeen = 0)
        assertNull(app.toRisk())
        val risky = app.copy(riskLevel = RiskLevel.HIGH, riskScore = 70, riskReasons = "First\nSecond\n")
        assertEquals(listOf("First", "Second"), risky.toRisk()?.reasons)
    }

    @Test
    fun `hourly buckets cover the last 24 local hours oldest first`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 1, 15, 10, 47, 0, 0, zone).toInstant().toEpochMilli()
        val currentHour = ZonedDateTime.of(2026, 1, 15, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val buckets = hourlyBuckets(listOf(HourlyBytesRow(currentHour, 5, 7)), now, zone)
        assertEquals(24, buckets.size)
        assertEquals(currentHour - 23 * 3_600_000L, buckets.first().start)
        assertEquals(currentHour, buckets.last().start)
        assertEquals(5, buckets.last().bytesSent)
        assertEquals(0, buckets.first().bytesSent)
    }

    @Test
    fun `daily buckets sum hours per local day`() {
        val zone = ZoneId.of("Asia/Kolkata")
        val now = ZonedDateTime.of(2026, 1, 15, 10, 0, 0, 0, zone).toInstant().toEpochMilli()
        val today9 = ZonedDateTime.of(2026, 1, 15, 9, 0, 0, 0, zone).toInstant().toEpochMilli()
        val yesterday23 = ZonedDateTime.of(2026, 1, 14, 23, 0, 0, 0, zone).toInstant().toEpochMilli()
        val buckets = dailyBuckets(
            listOf(HourlyBytesRow(today9, 1, 2), HourlyBytesRow(today9 + 3_600_000L, 3, 4), HourlyBytesRow(yesterday23, 10, 20)),
            now,
            zone,
        )
        assertEquals(7, buckets.size)
        assertEquals(4, buckets.last().bytesSent)
        assertEquals(6, buckets.last().bytesReceived)
        assertEquals(10, buckets[5].bytesSent)
    }
}
