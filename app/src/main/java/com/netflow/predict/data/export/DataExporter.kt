package com.netflow.predict.data.export

import android.content.Context
import android.net.Uri
import com.google.gson.stream.JsonWriter
import com.netflow.predict.data.capture.ConnectionFlags
import com.netflow.predict.data.local.NetFlowDatabase
import com.netflow.predict.data.local.dao.DnsExportRow
import com.netflow.predict.data.local.entity.AlertRow
import com.netflow.predict.data.local.entity.ConnectionDetailRow
import com.netflow.predict.ui.state.ExportFormat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Row counts of a finished export. */
data class ExportSummary(val connections: Int, val dnsQueries: Int, val alerts: Int)

/** Reads the logs page by page; abstracted so the formatting is unit-tested without a database. */
interface ExportSource {
    suspend fun connections(afterId: Long, limit: Int): List<ConnectionDetailRow>
    suspend fun dnsQueries(afterId: Long, limit: Int): List<DnsExportRow>
    suspend fun alerts(afterId: Long, limit: Int): List<AlertRow>
}

/**
 * Writes connections, DNS queries and alerts as CSV (three sections, each with its own header)
 * or JSON. Streams page by page, so memory stays flat with hundreds of thousands of rows.
 */
class ExportWriter(private val source: ExportSource, private val pageSize: Int = 1_000) {

    suspend fun write(format: ExportFormat, writer: Writer, exportedAt: Long): ExportSummary = when (format) {
        ExportFormat.CSV -> writeCsv(writer)
        ExportFormat.JSON -> writeJson(writer, exportedAt)
    }

    // ── CSV ──────────────────────────────────────────────────────────────────

    private suspend fun writeCsv(out: Writer): ExportSummary {
        out.append("# NetFlow export: connections\r\n")
        Csv.row(out, CONNECTION_COLUMNS)
        val connections = forEachPage({ source.connections(it, pageSize) }, { it.connection.id }) { row ->
            Csv.row(out, connectionValues(row))
        }
        out.append("\r\n# NetFlow export: DNS queries\r\n")
        Csv.row(out, DNS_COLUMNS)
        val dns = forEachPage({ source.dnsQueries(it, pageSize) }, { it.query.id }) { row ->
            Csv.row(out, dnsValues(row))
        }
        out.append("\r\n# NetFlow export: alerts\r\n")
        Csv.row(out, ALERT_COLUMNS)
        val alerts = forEachPage({ source.alerts(it, pageSize) }, { it.alert.id }) { row ->
            Csv.row(out, alertValues(row))
        }
        out.flush()
        return ExportSummary(connections, dns, alerts)
    }

    // ── JSON ─────────────────────────────────────────────────────────────────

    private suspend fun writeJson(out: Writer, exportedAt: Long): ExportSummary {
        val json = JsonWriter(out).apply { setIndent("  ") }
        json.beginObject()
        json.name("format").value("netflow-export")
        json.name("version").value(1)
        json.name("exportedAt").value(iso(exportedAt))
        json.name("connections").beginArray()
        val connections = forEachPage({ source.connections(it, pageSize) }, { it.connection.id }) { row ->
            writeObject(json, CONNECTION_COLUMNS, connectionValues(row))
        }
        json.endArray()
        json.name("dnsQueries").beginArray()
        val dns = forEachPage({ source.dnsQueries(it, pageSize) }, { it.query.id }) { row ->
            writeObject(json, DNS_COLUMNS, dnsValues(row))
        }
        json.endArray()
        json.name("alerts").beginArray()
        val alerts = forEachPage({ source.alerts(it, pageSize) }, { it.alert.id }) { row ->
            writeObject(json, ALERT_COLUMNS, alertValues(row))
        }
        json.endArray()
        json.endObject()
        json.flush()
        return ExportSummary(connections, dns, alerts)
    }

    private fun writeObject(json: JsonWriter, names: List<String>, values: List<Any?>) {
        json.beginObject()
        names.forEachIndexed { i, name ->
            json.name(name)
            when (val value = values[i]) {
                null -> json.nullValue()
                is Boolean -> json.value(value)
                is Number -> json.value(value)
                else -> json.value(value.toString())
            }
        }
        json.endObject()
    }

    private suspend inline fun <T> forEachPage(
        crossinline load: suspend (afterId: Long) -> List<T>,
        crossinline idOf: (T) -> Long,
        block: (T) -> Unit,
    ): Int {
        var afterId = 0L
        var count = 0
        while (true) {
            val page = load(afterId)
            if (page.isEmpty()) return count
            page.forEach(block)
            count += page.size
            afterId = idOf(page.last())
            if (page.size < pageSize) return count
        }
    }

    // ── Columns ──────────────────────────────────────────────────────────────

    private fun connectionValues(row: ConnectionDetailRow): List<Any?> {
        val c = row.connection
        return listOf(
            c.id, iso(c.startTime), c.endTime?.let(::iso), row.packageName, row.appLabel, c.uid,
            c.transport.name, c.appProtocol.name, c.ipVersion, c.srcPort, c.dstIp, c.dstPort,
            c.host, c.sni, c.dnsName, c.httpHost, c.alpn.joinToString(" ").ifEmpty { null }, c.tlsVersion, c.hasEch,
            c.category.name, row.organization, row.service, c.bytesOut, c.bytesIn, c.packetsOut, c.packetsIn,
            c.state.name, c.closeReason, c.screenOnAtStart, c.networkType.name,
            ConnectionFlags.toSet(c.flags).joinToString(" ") { it.name }.ifEmpty { null },
        )
    }

    private fun dnsValues(row: DnsExportRow): List<Any?> {
        val q = row.query
        return listOf(
            q.id, iso(q.timestamp), row.packageName, row.appLabel, q.uid, q.domain, q.queryType, q.responseCode,
            q.answers.joinToString(" ").ifEmpty { null }, q.cnames.joinToString(" ").ifEmpty { null },
            q.ttlSeconds, q.latencyMs, q.blocked, q.server, q.viaVirtualDns, q.category.name,
        )
    }

    private fun alertValues(row: AlertRow): List<Any?> {
        val a = row.alert
        return listOf(
            a.id, iso(a.createdAt), a.type.name, a.severity.name, a.title, a.description,
            row.packageName, row.appLabel, a.domain, a.connectionId, a.isRead, a.isDismissed,
        )
    }

    companion object {
        val CONNECTION_COLUMNS = listOf(
            "id", "start_time", "end_time", "app_package", "app_name", "uid",
            "transport", "protocol", "ip_version", "source_port", "destination_ip", "destination_port",
            "host", "sni", "dns_name", "http_host", "alpn", "tls_version", "ech",
            "category", "organization", "service", "bytes_sent", "bytes_received", "packets_sent", "packets_received",
            "state", "close_reason", "screen_on_at_start", "network", "flags",
        )
        val DNS_COLUMNS = listOf(
            "id", "time", "app_package", "app_name", "uid", "domain", "query_type", "response_code",
            "answers", "cnames", "ttl_seconds", "latency_ms", "blocked", "server", "via_system_resolver", "category",
        )
        val ALERT_COLUMNS = listOf(
            "id", "time", "type", "severity", "title", "description",
            "app_package", "app_name", "domain", "connection_id", "read", "dismissed",
        )

        fun iso(epochMs: Long): String = Instant.ofEpochMilli(epochMs).toString()
    }
}

/** RFC 4180 CSV with protection against spreadsheet formula injection. */
object Csv {
    private val FORMULA_PREFIXES = charArrayOf('=', '+', '-', '@', '\t', '\r')

    fun row(out: Appendable, values: List<Any?>) {
        values.forEachIndexed { i, value ->
            if (i > 0) out.append(',')
            out.append(field(value))
        }
        out.append("\r\n")
    }

    /** Formats one field: numbers and booleans as is, text quoted when needed and neutralised if it starts like a formula. */
    fun field(value: Any?): String = when (value) {
        null -> ""
        is Number, is Boolean -> value.toString()
        else -> {
            val text = value.toString().let { if (it.isNotEmpty() && it[0] in FORMULA_PREFIXES) "'$it" else it }
            if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
                "\"" + text.replace("\"", "\"\"") + "\""
            } else {
                text
            }
        }
    }
}

/** Exports the logs to a document the user picked with ACTION_CREATE_DOCUMENT. */
@Singleton
class DataExporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val db: NetFlowDatabase,
) {
    private val source = object : ExportSource {
        override suspend fun connections(afterId: Long, limit: Int) = db.connectionDao().exportPage(afterId, limit)
        override suspend fun dnsQueries(afterId: Long, limit: Int) = db.dnsQueryDao().exportPage(afterId, limit)
        override suspend fun alerts(afterId: Long, limit: Int) = db.alertDao().exportPage(afterId, limit)
    }

    suspend fun export(uri: Uri, format: ExportFormat): ExportSummary = withContext(Dispatchers.IO) {
        openOutput(uri).use { stream ->
            BufferedWriter(OutputStreamWriter(stream, Charsets.UTF_8)).use { writer ->
                ExportWriter(source).write(format, writer, System.currentTimeMillis())
            }
        }
    }

    /** Truncating mode first; some document providers only support plain "w". */
    private fun openOutput(uri: Uri): OutputStream {
        val resolver = context.contentResolver
        return try {
            resolver.openOutputStream(uri, "wt")
        } catch (_: FileNotFoundException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: resolver.openOutputStream(uri, "w") ?: throw IOException("The destination cannot be written")
    }
}
