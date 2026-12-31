package com.netflow.predict.data.capture

import com.netflow.predict.engine.dpi.PiiType
import java.util.Locale

/** Text helpers for alert and notification copy produced outside the UI layer. */
object TextFormat {

    /** Decimal (SI) byte size with one decimal above 1 kB, e.g. "12.4 MB". */
    fun bytes(value: Long): String {
        val abs = value.coerceAtLeast(0)
        if (abs < 1_000) return "$abs B"
        val units = arrayOf("kB", "MB", "GB", "TB")
        var size = abs / 1_000.0
        var unit = 0
        while (size >= 1_000 && unit < units.size - 1) {
            size /= 1_000
            unit++
        }
        return String.format(Locale.US, if (size >= 100) "%.0f %s" else "%.1f %s", size, units[unit])
    }

    /** Human label of a personal-data type, e.g. "Email address". */
    fun piiLabel(type: PiiType): String = when (type) {
        PiiType.EMAIL -> "Email address"
        PiiType.PHONE_NUMBER -> "Phone number"
        PiiType.CARD_NUMBER -> "Payment card number"
        PiiType.IMEI -> "IMEI"
        PiiType.ADVERTISING_ID -> "Advertising ID"
        PiiType.DEVICE_ID -> "Device ID"
        PiiType.LOCATION -> "Location"
        PiiType.CREDENTIALS -> "Password or PIN"
        PiiType.AUTH_TOKEN -> "Access token"
        PiiType.SESSION_COOKIE -> "Session cookie"
    }

    /** "a", "a and b", "a, b and c". */
    fun joinList(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
    }

    /** "Service (Organization)", "Organization", or null. */
    fun serviceName(service: String?, organization: String?): String? = when {
        service != null && organization != null && !service.contains(organization, ignoreCase = true) ->
            "$service ($organization)"
        service != null -> service
        else -> organization
    }
}
