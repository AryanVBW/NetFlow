package com.netflow.predict.ui.viewmodel

import com.netflow.predict.data.capture.TextFormat
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.dpi.PiiType
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.ConnectionFlag
import com.netflow.predict.ui.state.FlagExplanation
import com.netflow.predict.ui.state.Severity
import com.netflow.predict.ui.state.VisibilityIssue
import com.netflow.predict.ui.state.VisibilityIssueType

/** User-facing labels and explanations derived from recorded data. */
internal object Labels {

    /** "TLS 1.3", "QUIC", "HTTP", "DNS", "DoT", "TCP" or "UDP". */
    fun protocol(appProtocol: AppProtocol, tlsVersion: String?, transport: Transport): String = when (appProtocol) {
        AppProtocol.TLS -> when {
            tlsVersion.isNullOrBlank() -> "TLS"
            // The parser reports "SSL 3.0" for the pre-TLS protocol and bare numbers otherwise.
            tlsVersion.startsWith("SSL") || tlsVersion.startsWith("TLS") -> tlsVersion
            else -> "TLS $tlsVersion"
        }
        AppProtocol.QUIC -> "QUIC"
        AppProtocol.HTTP -> "HTTP"
        AppProtocol.DNS -> "DNS"
        AppProtocol.DOT -> "DoT"
        AppProtocol.UNKNOWN -> transport.name
    }

    fun network(type: NetworkType): String = when (type) {
        NetworkType.WIFI -> "Wi-Fi"
        NetworkType.CELLULAR -> "Mobile data"
        NetworkType.ETHERNET -> "Ethernet"
        NetworkType.OTHER -> "Other network"
        NetworkType.NONE -> "No network"
    }

    fun pii(type: PiiType?): String = type?.let(TextFormat::piiLabel) ?: "Personal data"

    /** Readable form of the engine's machine-friendly close reasons. */
    fun closeReason(reason: String?): String? = when (reason) {
        null -> null
        "fin" -> "Closed normally"
        "rst_app" -> "Reset by the app"
        "rst_remote" -> "Reset by the server"
        "timeout" -> "Timed out"
        "idle" -> "Closed after being idle"
        "policy" -> "Blocked by your rules"
        "connect_failed" -> "Could not connect"
        "connect_timeout" -> "Server did not respond"
        "unreachable" -> "Destination unreachable"
        "quic_blocked" -> "QUIC blocked, app switched to TCP"
        "dot_blocked" -> "Encrypted DNS probe blocked"
        "no_dns_server" -> "No DNS server available"
        "evicted" -> "Closed to free resources"
        "error" -> "Closed after an error"
        "stopped", "monitoring_stopped" -> "Monitoring stopped"
        else -> reason.replace('_', ' ').replaceFirstChar(Char::uppercase)
    }

    /** "Firebase Analytics · Google", "Google", or null. */
    fun serviceDescription(service: String?, organization: String?): String? = when {
        service != null && organization != null && !service.equals(organization, ignoreCase = true) ->
            "$service · $organization"
        else -> service ?: organization
    }

    /** Why a connection carries [flag], phrased for this connection. */
    fun explain(
        flag: ConnectionFlag,
        host: String,
        category: DomainCategory,
        service: String?,
        organization: String?,
    ): FlagExplanation {
        val operator = serviceDescription(service, organization)?.let { " ($it)" }.orEmpty()
        return when (flag) {
            ConnectionFlag.TRACKER -> FlagExplanation(
                flag = flag,
                title = if (category == DomainCategory.ADVERTISING) "Advertising tracker" else "Analytics tracker",
                body = "$host$operator is used for " +
                    (if (category == DomainCategory.ADVERTISING) "advertising" else "analytics and telemetry") +
                    ". Trackers collect data about how you use apps, often across many apps.",
                severity = Severity.MEDIUM,
            )
            ConnectionFlag.AI_SERVICE -> FlagExplanation(
                flag = flag,
                title = "Generative-AI service",
                body = "$host$operator is an AI service. Anything the app sends here may be processed and " +
                    "stored by that provider.",
                severity = Severity.LOW,
            )
            ConnectionFlag.CLEARTEXT -> FlagExplanation(
                flag = flag,
                title = "Not encrypted",
                body = "This connection is not encrypted. Anyone on the network path, such as a public Wi-Fi " +
                    "operator, can read or change what is sent.",
                severity = Severity.MEDIUM,
            )
            ConnectionFlag.PII -> FlagExplanation(
                flag = flag,
                title = "Personal data sent unencrypted",
                body = "NetFlow found personal data in an unencrypted request on this connection. " +
                    "Only redacted samples are stored.",
                severity = Severity.HIGH,
            )
            ConnectionFlag.LARGE_UPLOAD -> FlagExplanation(
                flag = flag,
                title = "Large upload",
                body = "This connection was part of an upload burst above your alert threshold.",
                severity = Severity.MEDIUM,
            )
            ConnectionFlag.BACKGROUND -> FlagExplanation(
                flag = flag,
                title = "Started in the background",
                body = "The screen was off when the app opened this connection.",
                severity = Severity.INFO,
            )
            ConnectionFlag.DNS_BYPASS -> FlagExplanation(
                flag = flag,
                title = "Own DNS resolver",
                body = "The app looks up names with its own resolver instead of the system's. NetFlow still sees " +
                    "the connections, but not always the names behind them.",
                severity = Severity.LOW,
            )
            ConnectionFlag.ECH -> FlagExplanation(
                flag = flag,
                title = "Encrypted Client Hello",
                body = "The real server name is encrypted. $host is only the provider's public name.",
                severity = Severity.INFO,
            )
            ConnectionFlag.DIRECT_IP -> FlagExplanation(
                flag = flag,
                title = "No DNS lookup",
                body = "The app connected to a fixed IP address without looking up a name first.",
                severity = Severity.LOW,
            )
            ConnectionFlag.BLOCKED -> FlagExplanation(
                flag = flag,
                title = "Blocked",
                body = "NetFlow stopped this connection because of your rules or capture settings.",
                severity = Severity.INFO,
            )
        }
    }

    fun visibility(type: VisibilityIssueType): VisibilityIssue = when (type) {
        VisibilityIssueType.PRIVATE_DNS_STRICT -> VisibilityIssue(
            type = type,
            title = "Private DNS hides lookups",
            body = "Private DNS uses a fixed provider, so DNS queries are encrypted and NetFlow cannot list them. " +
                "Most connections are still named from their TLS server name. Set Private DNS to Automatic for full visibility.",
        )
        VisibilityIssueType.NOTIFICATIONS_DISABLED -> VisibilityIssue(
            type = type,
            title = "Alerts cannot reach you",
            body = "Notifications are turned off for NetFlow, so important privacy alerts only appear inside the app.",
        )
        VisibilityIssueType.BATTERY_OPTIMIZED -> VisibilityIssue(
            type = type,
            title = "Battery optimisation is on",
            body = "Some devices stop background services to save power. Allow NetFlow to run unrestricted so " +
                "monitoring is not interrupted.",
        )
        VisibilityIssueType.VPN_PERMISSION_MISSING -> VisibilityIssue(
            type = type,
            title = "VPN permission needed",
            body = "Another VPN app is active, or NetFlow's VPN permission was revoked. Grant it again to resume monitoring.",
        )
    }
}
