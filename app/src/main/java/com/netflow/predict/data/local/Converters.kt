package com.netflow.predict.data.local

import androidx.room.TypeConverter
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.netflow.predict.engine.AppProtocol
import com.netflow.predict.engine.ConnectionState
import com.netflow.predict.engine.NetworkType
import com.netflow.predict.engine.Transport
import com.netflow.predict.engine.intel.DomainCategory
import com.netflow.predict.ui.state.AlertType
import com.netflow.predict.ui.state.RiskLevel
import com.netflow.predict.ui.state.Severity

/**
 * Room type converters. Enums are stored by name and parsed defensively, so a value written by
 * another app version never crashes a query; string lists are stored as JSON arrays.
 */
class Converters {

    // ── Enums ────────────────────────────────────────────────────────────────

    @TypeConverter fun fromCategory(value: DomainCategory): String = value.name
    @TypeConverter fun toCategory(value: String?): DomainCategory = enumOrDefault(value, DomainCategory.UNKNOWN)

    @TypeConverter fun fromTransport(value: Transport): String = value.name
    @TypeConverter fun toTransport(value: String?): Transport = enumOrDefault(value, Transport.TCP)

    @TypeConverter fun fromAppProtocol(value: AppProtocol): String = value.name
    @TypeConverter fun toAppProtocol(value: String?): AppProtocol = enumOrDefault(value, AppProtocol.UNKNOWN)

    @TypeConverter fun fromConnectionState(value: ConnectionState): String = value.name
    @TypeConverter fun toConnectionState(value: String?): ConnectionState = enumOrDefault(value, ConnectionState.CLOSED)

    @TypeConverter fun fromNetworkType(value: NetworkType): String = value.name
    @TypeConverter fun toNetworkType(value: String?): NetworkType = enumOrDefault(value, NetworkType.OTHER)

    @TypeConverter fun fromAlertType(value: AlertType): String = value.name
    @TypeConverter fun toAlertType(value: String?): AlertType = enumOrDefault(value, AlertType.TRACKER_ACTIVITY)

    @TypeConverter fun fromSeverity(value: Severity): String = value.name
    @TypeConverter fun toSeverity(value: String?): Severity = enumOrDefault(value, Severity.INFO)

    @TypeConverter fun fromRiskLevel(value: RiskLevel): String = value.name
    @TypeConverter fun toRiskLevel(value: String?): RiskLevel = enumOrDefault(value, RiskLevel.UNKNOWN)

    // ── Lists ────────────────────────────────────────────────────────────────

    @TypeConverter fun fromStringList(value: List<String>): String = encodeStringList(value)
    @TypeConverter fun toStringList(value: String?): List<String> = decodeStringList(value)

    companion object {
        private val gson = Gson()

        inline fun <reified E : Enum<E>> enumOrDefault(value: String?, default: E): E =
            if (value == null) default else try {
                enumValueOf<E>(value)
            } catch (_: Exception) {
                default
            }

        /** Encodes a list as a JSON array ("[]" when empty). */
        fun encodeStringList(value: List<String>): String = if (value.isEmpty()) "[]" else gson.toJson(value)

        fun decodeStringList(value: String?): List<String> {
            if (value.isNullOrEmpty() || value == "[]") return emptyList()
            return try {
                gson.fromJson(value, Array<String>::class.java)?.filterNotNull().orEmpty()
            } catch (_: JsonParseException) {
                emptyList()
            }
        }
    }
}
