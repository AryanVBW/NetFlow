package com.netflow.predict.data.export

import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.local.dao.DnsExportRow
import com.netflow.predict.data.local.entity.AlertEntity
import com.netflow.predict.data.local.entity.AlertRow
import com.netflow.predict.data.local.entity.ConnectionDetailRow
import com.netflow.predict.data.local.entity.ConnectionEntity
import com.netflow.predict.data.local.entity.DnsQueryEntity
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.state.ExportFormat
import com.netflow.predict.ui.state.Severity
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringWriter

class ExportWriterTest {

    // ── CSV fields ───────────────────────────────────────────────────────────

    @Test
    fun `plain text, numbers and booleans are written as is`() {
        assertEquals("example.com", Csv.field("example.com"))
        assertEquals("42", Csv.field(42L))
        assertEquals("true", Csv.field(true))
        assertEquals("", Csv.field(null))
    }

    @Test
    fun `fields with separators, quotes or line breaks are quoted with doubled quotes`() {
        assertEquals("\"a,b\"", Csv.field("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", Csv.field("say \"hi\""))
        assertEquals("\"line1\nline2\"", Csv.field("line1\nline2"))
        assertEquals("\"cr\rhere\"", Csv.field("cr\rhere"))
    }

    @Test
    fun `text that starts like a spreadsheet formula is neutralised`() {
        assertEquals("'=HYPERLINK(\"x\")".let { "\"" + it.replace("\"", "\"\"") + "\"" }, Csv.field("=HYPERLINK(\"x\")"))
        assertEquals("'+1", Csv.field("+1"))
        assertEquals("'-cmd", Csv.field("-cmd"))
        assertEquals("'@SUM(A1)", Csv.field("@SUM(A1)"))
        assertEquals("-5", Csv.field(-5))
    }

    @Test
    fun `rows end with CRLF`() {
        val out = StringBuilder()
        Csv.row(out, listOf("a", 1, null, "b,c"))
        assertEquals("a,1,,\"b,c\"\r\n", out.toString())
    }

    // ── Whole exports ────────────────────────────────────────────────────────

    private class FakeSource(
        private val connections: List<ConnectionDetailRow>,
        private val dns: List<DnsExportRow>,
        private val alerts: List<AlertRow>,
    ) : ExportSource {
        var connectionCalls = 0

        override suspend fun connections(afterId: Long, limit: Int): List<ConnectionDetailRow> {
            connectionCalls++
            return connections.filter { it.connection.id > afterId }.take(limit)
        }

        override suspend fun dnsQueries(afterId: Long, limit: Int) = dns.filter { it.query.id > afterId }.take(limit)

        override suspend fun alerts(afterId: Long, limit: Int) = alerts.filter { it.alert.id > afterId }.take(limit)
    }

    private fun connection(id: Long, host: String = "example.com") = ConnectionDetailRow(
        connection = ConnectionEntity(
            id = id,
            appId = 1,
            uid = 10_100,
            domainId = 3,
            host = host,
            dstIp = "93.184.216.34",
            dstPort = 443,
            srcPort = 40_000 + id.toInt(),
            transport = Transport.TCP,
            appProtocol = AppProtocol.TLS,
            ipVersion = 4,
            sni = host,
            dnsName = host,
            httpHost = null,
            alpn = listOf("h2", "http/1.1"),
            tlsVersion = "1.3",
            hasEch = false,
            category = DomainCategory.ANALYTICS,
            startTime = 1_700_000_000_000L + id,
            lastActivity = 1_700_000_000_500L,
            endTime = null,
            bytesOut = 1_200,
            bytesIn = 34_000,
            packetsOut = 4,
            packetsIn = 30,
            state = ConnectionState.OPEN,
            closeReason = null,
            screenOnAtStart = true,
            networkType = NetworkType.WIFI,
            flags = ConnectionFlags.of(ConnectionFlag.TRACKER) or ConnectionFlags.SYSTEM_APP,
        ),
        packageName = "com.example.app",
        appLabel = "Example, Inc.",
        appIsSystem = false,
        domainName = host,
        organization = "Example Org",
        service = "Example SDK",
        domainBlocked = false,
        domainTrusted = false,
    )

    private val dnsRow = DnsExportRow(
        query = DnsQueryEntity(
            id = 1,
            timestamp = 1_700_000_000_000L,
            appId = 1,
            uid = 10_100,
            domain = "example.com",
            queryType = "A",
            responseCode = "NOERROR",
            answers = listOf("93.184.216.34", "93.184.216.35"),
            cnames = emptyList(),
            ttlSeconds = 300,
            latencyMs = 12,
            blocked = false,
            server = "1.1.1.1",
            viaVirtualDns = true,
            category = DomainCategory.UNKNOWN,
        ),
        packageName = "com.example.app",
        appLabel = "Example",
    )

    private val alertRow = AlertRow(
        alert = AlertEntity(
            id = 9,
            type = AlertType.PII_LEAK,
            severity = Severity.HIGH,
            title = "Example sent personal data unencrypted",
            description = "Example sent email address to example.com without encryption.",
            appId = 1,
            domain = "example.com",
            connectionId = 1,
            createdAt = 1_700_000_000_000L,
            dedupeKey = "PII_LEAK:1:example.com:0",
        ),
        appUid = 10_100,
        packageName = "com.example.app",
        appLabel = "Example",
        appIsSystem = false,
    )

    @Test
    fun `csv export has three sections with headers and streams every page`() = runTest {
        val source = FakeSource((1L..5L).map { connection(it) }, listOf(dnsRow), listOf(alertRow))
        val out = StringWriter()
        val summary = ExportWriter(source, pageSize = 2).write(ExportFormat.CSV, out, exportedAt = 0)

        assertEquals(ExportSummary(connections = 5, dnsQueries = 1, alerts = 1), summary)
        assertEquals("pages of 2, 2, 1", 3, source.connectionCalls)
        val lines = out.toString().split("\r\n")
        assertEquals("# NetFlow export: connections", lines[0])
        assertEquals(ExportWriter.CONNECTION_COLUMNS.joinToString(","), lines[1])
        assertTrue(lines[2].startsWith("1,2023-11-14T22:13:20.001Z,,com.example.app,\"Example, Inc.\",10100,TCP,TLS,4,"))
        assertTrue(lines[2].endsWith(",OPEN,,true,WIFI,TRACKER"))
        val dnsHeader = lines.indexOf("# NetFlow export: DNS queries")
        assertEquals(ExportWriter.DNS_COLUMNS.joinToString(","), lines[dnsHeader + 1])
        assertTrue(lines[dnsHeader + 2].contains("93.184.216.34 93.184.216.35"))
        val alertHeader = lines.indexOf("# NetFlow export: alerts")
        assertTrue(lines[alertHeader + 2].startsWith("9,2023-11-14T22:13:20Z,PII_LEAK,HIGH,"))
    }

    @Test
    fun `json export is a valid document with typed values`() = runTest {
        val source = FakeSource(listOf(connection(1)), listOf(dnsRow), listOf(alertRow))
        val out = StringWriter()
        ExportWriter(source).write(ExportFormat.JSON, out, exportedAt = 1_700_000_000_000L)

        val json = JSONObject(out.toString())
        assertEquals("netflow-export", json.getString("format"))
        assertEquals("2023-11-14T22:13:20Z", json.getString("exportedAt"))
        val first = json.getJSONArray("connections").getJSONObject(0)
        assertEquals(1, first.getLong("id"))
        assertEquals(1_200, first.getLong("bytes_sent"))
        assertEquals("h2 http/1.1", first.getString("alpn"))
        assertTrue(first.isNull("end_time"))
        assertEquals(false, first.getBoolean("ech"))
        assertEquals("TRACKER", first.getString("flags"))
        assertEquals("NOERROR", json.getJSONArray("dnsQueries").getJSONObject(0).getString("response_code"))
        assertEquals("HIGH", json.getJSONArray("alerts").getJSONObject(0).getString("severity"))
    }

    @Test
    fun `empty database exports headers only`() = runTest {
        val out = StringWriter()
        val summary = ExportWriter(FakeSource(emptyList(), emptyList(), emptyList())).write(ExportFormat.CSV, out, 0)
        assertEquals(ExportSummary(0, 0, 0), summary)
        assertEquals(9, out.toString().split("\r\n").size)
    }
}
