package com.netflow.predict.engine.dpi

import java.util.Locale
import kotlin.math.abs

// ═════════════════════════════════════════════════════════════════════════════
//  Personal-data detectors used by SensitiveDataScanner. Two kinds:
//   • key-context rules: a field name says what the value is (phone=…, lat=…)
//     and the value must also have the right shape;
//   • shape rules that work anywhere: e-mail addresses, JWTs, E.164 numbers,
//     separator-formatted card numbers and high-precision "lat,lng" pairs.
//  Every detector is a linear, regex-free scan. Redacted samples never contain
//  the full value.
// ═════════════════════════════════════════════════════════════════════════════

/** Collects findings with de-duplication and a hard cap. Raw values are never stored. */
internal class PiiCollector(private val limit: Int) {
    val findings = ArrayList<PiiFinding>()
    private val seen = HashSet<String>()

    val isFull: Boolean get() = findings.size >= limit

    /** A place in the request: [location] is shown to the user, [source] groups locations (e.g. "query"). */
    fun at(location: String, source: String): Site = Site(location, source)

    inner class Site(val location: String, val source: String) {
        val isFull: Boolean get() = this@PiiCollector.isFull

        /**
         * Records a finding unless this type was already reported at this location or with the
         * same sample, or (for locations, which come in lat/lon pairs) from the same source.
         */
        fun report(type: PiiType, redactedSample: String) {
            if (isFull) return
            val locationKey = "${type.ordinal}@$location"
            val sampleKey = "${type.ordinal}#$redactedSample"
            val sourceKey = "${type.ordinal}^$source"
            if (locationKey in seen || sampleKey in seen) return
            if (type == PiiType.LOCATION && sourceKey in seen) return
            seen.add(locationKey)
            seen.add(sampleKey)
            seen.add(sourceKey)
            findings.add(PiiFinding(type = type, location = location, redactedSample = redactedSample))
        }
    }
}

internal object PiiDetectors {

    private const val BULLETS = "••••"
    private const val MAX_TOKEN_LENGTH = 8_192

    // ── Key vocabulary (normalised: lower-case letters and digits only) ─────

    private val credentialKeys = setOf(
        "password", "passwd", "pwd", "pass", "passcode", "passphrase", "secret", "clientsecret",
        "pin", "pincode", "userpassword", "newpassword", "oldpassword", "currentpassword",
        "confirmpassword", "passwordconfirmation", "loginpassword",
    )
    private val credentialSuffixes = listOf("password", "passwd", "passphrase", "passcode", "secret", "pwd")

    private val tokenKeys = setOf(
        "token", "accesstoken", "authtoken", "refreshtoken", "idtoken", "sessiontoken", "apikey",
        "apitoken", "auth", "authorization", "jwt", "bearer", "oauthtoken", "accesskey", "sessionid",
        "session", "sessionkey", "securitytoken", "usertoken",
    )
    private val tokenSuffixes = listOf("token", "apikey", "accesskey", "authkey", "jwt")
    private val notAuthTokenMarkers = listOf(
        "csrf", "xsrf", "push", "fcm", "gcm", "apns", "device", "registration", "page", "next",
        "continuation", "cursor", "sync", "captcha", "amp", "nonce", "state",
    )

    private val advertisingKeys = setOf(
        "gaid", "adid", "aaid", "idfa", "ifa", "advertisingid", "adidentifier", "googleadid",
        "googleaid", "gpsadid", "androidadid", "androidadvertisingid", "adtrackingid", "rdid", "oaid",
        "fireadid", "amazonadid", "maid", "mobileadid", "deviceadid", "gadid", "advertiserid",
    )
    private val advertisingSuffixes = listOf("advertisingid", "gaid", "idfa", "aaid", "gpsadid")

    private val deviceKeys = setOf(
        "androidid", "deviceid", "udid", "serial", "serialno", "serialnumber", "hwid", "hardwareid",
        "ssaid", "imsi", "iccid", "macaddress", "mac", "wifimac", "bluetoothmac", "btmac", "devid",
        "deviceuuid", "deviceserial",
    )
    private val deviceSuffixes = listOf(
        "androidid", "deviceid", "serialnumber", "macaddress", "hardwareid", "deviceuuid",
    )
    private val macKeys = setOf("mac", "macaddress", "wifimac", "bluetoothmac", "btmac")

    private val imeiKeys = setOf("imei", "imei1", "imei2", "deviceimei", "imeinumber", "imeino")

    private val phoneKeys = setOf(
        "phone", "phonenumber", "phoneno", "phonenum", "mobile", "mobilephone", "mobilenumber",
        "mobileno", "msisdn", "tel", "telephone", "telno", "cell", "cellphone", "cellnumber",
        "contactnumber",
    )
    private val phoneSuffixes = listOf(
        "phone", "phonenumber", "phoneno", "mobilenumber", "mobileno", "msisdn", "telephone",
    )

    private val cardKeys = setOf(
        "cc", "ccnum", "ccnumber", "cardnumber", "cardno", "cardnum", "pan", "creditcard",
        "creditcardnumber", "card", "debitcard",
    )
    private val cardSuffixes = listOf("cardnumber", "cardno", "ccnumber", "creditcard", "cardnum")
    private val maestroPrefixes = setOf(5018, 5020, 5038, 5893, 6304, 6759, 6761, 6762, 6763)

    private val latitudeKeys = setOf("lat", "latitude", "userlat", "geolat", "locationlat")
    private val longitudeKeys = setOf(
        "lon", "lng", "long", "longitude", "userlng", "userlon", "geolng", "geolon", "locationlng",
    )
    private val coordinatePairKeys = setOf(
        "ll", "latlng", "latlon", "latlong", "lnglat", "geo", "geolocation", "location", "loc",
        "coords", "coordinates", "gps",
    )

    private val junkValues = setOf(
        "null", "nil", "none", "undefined", "unknown", "true", "false", "yes", "no", "n/a", "na",
        "default", "test", "empty", "0", "-1",
    )

    private val fileExtensions = setOf(
        "png", "jpg", "jpeg", "gif", "webp", "svg", "bmp", "ico", "js", "mjs", "css", "json", "html",
        "htm", "xml", "txt", "pdf", "mp3", "mp4", "webm", "woff", "woff2", "ttf", "otf", "map",
        "avif", "heic",
    )

    /** "user[Email]" → "useremail", "X-Advertising-Id" → "advertisingid" (leading "x-" dropped). */
    fun normalizeKey(key: String): String {
        val out = StringBuilder(minOf(key.length, 64))
        val start = if (key.length > 2 && (key[0] == 'x' || key[0] == 'X') && key[1] == '-') 2 else 0
        for (i in start until minOf(key.length, 64)) {
            when (val c = key[i]) {
                in 'a'..'z', in '0'..'9' -> out.append(c)
                in 'A'..'Z' -> out.append(c + ('a' - 'A'))
                else -> Unit
            }
        }
        return out.toString()
    }

    private fun String.matchesKey(exact: Set<String>, suffixes: List<String>): Boolean =
        this in exact || suffixes.any { length > it.length && endsWith(it) }

    // ── Key-context classification ──────────────────────────────────────────

    /**
     * Classifies a (field name, value) pair. [key] is already normalised with [normalizeKey].
     * @return true if the key context produced a finding.
     */
    fun PiiCollector.Site.classifyKeyed(key: String, value: String): Boolean {
        if (key.isEmpty() || value.isEmpty() || value.lowercase(Locale.ROOT) in junkValues) return false
        val (type, sample) = keyedFinding(key, value) ?: return false
        report(type, sample)
        return true
    }

    private fun keyedFinding(key: String, value: String): Pair<PiiType, String>? = when {
        key.matchesKey(credentialKeys, credentialSuffixes) ->
            if (isCredentialValue(key, value)) PiiType.CREDENTIALS to redactSecret() else null
        key.matchesKey(tokenKeys, tokenSuffixes) && notAuthTokenMarkers.none { key.contains(it) } ->
            if (isTokenValue(value)) PiiType.AUTH_TOKEN to redactToken(value) else null
        key.matchesKey(advertisingKeys, advertisingSuffixes) ->
            if (isUuid(value) && !isZeroId(value)) PiiType.ADVERTISING_ID to redactUuid(value) else null
        key in imeiKeys || key.endsWith("imei") ->
            plainDigits(value)?.takeIf { it.length == 15 && luhn(it) && !isRepeated(it) }
                ?.let { PiiType.IMEI to redactDigits(it, keep = 2) }
        key.matchesKey(deviceKeys, deviceSuffixes) ->
            if (isDeviceIdValue(key, value)) PiiType.DEVICE_ID to redactId(value) else null
        key.matchesKey(phoneKeys, phoneSuffixes) ->
            phoneDigits(value)?.let { PiiType.PHONE_NUMBER to redactDigits(it, keep = 2) }
        key.matchesKey(cardKeys, cardSuffixes) ->
            cardDigits(value, requireGrouping = false)?.let { PiiType.CARD_NUMBER to redactDigits(it, keep = 4) }
        key in latitudeKeys ->
            coordinate(value, limit = 90.0)?.let { PiiType.LOCATION to "lat ≈ ${round1(it)}" }
        key in longitudeKeys ->
            coordinate(value, limit = 180.0)?.let { PiiType.LOCATION to "lon ≈ ${round1(it)}" }
        key in coordinatePairKeys -> coordinatePair(value, minDecimals = 3)?.let { (lat, lon) ->
            PiiType.LOCATION to "≈ ${round1(lat)}, ${round1(lon)}"
        }
        else -> null
    }

    private fun isCredentialValue(key: String, value: String): Boolean = when {
        value.length > 256 || value.all { it == '*' || it == '•' || it == 'x' || it == 'X' } -> false
        key == "pin" || key == "pincode" -> value.length in 4..8 && value.all { it in '0'..'9' }
        key == "pass" -> value.length >= 4
        key.endsWith("secret") -> value.length >= 8
        else -> true
    }

    /** Opaque credential-like token: ≥ 16 chars of token characters mixing letters and digits. */
    private fun isTokenValue(value: String): Boolean {
        if (value.length < 16 || value.length > MAX_TOKEN_LENGTH) return false
        var letters = 0
        var digits = 0
        for (c in value) {
            when (c) {
                in 'a'..'z', in 'A'..'Z' -> letters++
                in '0'..'9' -> digits++
                '-', '_', '.', '~', '+', '/', '=', ':', '%' -> Unit
                else -> return false
            }
        }
        return letters > 0 && digits > 0
    }

    private fun isDeviceIdValue(key: String, value: String): Boolean = when {
        key in macKeys -> isMacAddress(value)
        key == "imsi" -> plainDigits(value)?.length in 14..15
        key == "iccid" -> plainDigits(value)?.let { it.length in 18..22 } == true
        else -> isIdLike(value)
    }

    private fun isIdLike(value: String): Boolean {
        if (value.length !in 8..128 || isZeroId(value)) return false
        var digits = 0
        var alphanumerics = 0
        for (c in value) {
            when (c) {
                in '0'..'9' -> {
                    digits++
                    alphanumerics++
                }
                in 'a'..'z', in 'A'..'Z' -> alphanumerics++
                '-', '_', ':', '.' -> Unit
                else -> return false
            }
        }
        return digits > 0 && alphanumerics >= 8 && !isRepeated(value)
    }

    private fun isMacAddress(value: String): Boolean {
        if (value.length != 17) return false
        val separator = value[2]
        if (separator != ':' && separator != '-') return false
        for (i in value.indices) {
            val c = value[i]
            if (i % 3 == 2) {
                if (c != separator) return false
            } else if (Character.digit(c, 16) < 0) {
                return false
            }
        }
        val lower = value.lowercase(Locale.ROOT).replace('-', ':')
        return lower != "02:00:00:00:00:00" && lower != "00:00:00:00:00:00" && lower != "ff:ff:ff:ff:ff:ff"
    }

    private fun isUuid(value: String): Boolean {
        if (value.length != 36) return false
        for (i in value.indices) {
            val c = value[i]
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') return false
            } else if (Character.digit(c, 16) < 0) {
                return false
            }
        }
        return true
    }

    /** All zeros (e.g. a limit-ad-tracking advertising ID) once separators are ignored. */
    private fun isZeroId(value: String): Boolean = value.all { it == '0' || it == '-' || it == ':' }

    private fun isRepeated(value: String): Boolean = value.all { it == value[0] }

    // ── Numbers ─────────────────────────────────────────────────────────────

    private fun plainDigits(value: String): String? =
        value.trim().takeIf { it.isNotEmpty() && it.length <= 32 && it.all { c -> c in '0'..'9' } }

    /** 7–15 digits after removing a leading +, spaces, dashes, dots and parentheses; null otherwise. */
    private fun phoneDigits(value: String): String? {
        if (value.length > 32) return null
        val digits = StringBuilder(16)
        for ((i, c) in value.trim().withIndex()) {
            when (c) {
                in '0'..'9' -> digits.append(c)
                ' ', '-', '.', '(', ')' -> Unit
                '+' -> if (i != 0) return null
                else -> return null
            }
        }
        return digits.toString().takeIf { it.length in 7..15 && !isRepeated(it) }
    }

    /**
     * Digits of a payment card number: 13–19 digits passing Luhn and a known brand range.
     * With [requireGrouping] the digits must be written in 4-4-4-4(-3), 4-6-5 or 4-6-4 groups.
     */
    private fun cardDigits(value: String, requireGrouping: Boolean): String? {
        val text = value.trim()
        if (text.length > 23) return null
        val digits = StringBuilder(19)
        val groups = ArrayList<Int>(5)
        var separator = 0.toChar()
        var group = 0
        for (c in text) {
            when {
                c in '0'..'9' -> {
                    digits.append(c)
                    group++
                }
                (c == ' ' || c == '-') && group > 0 && (separator.code == 0 || separator == c) -> {
                    separator = c
                    groups.add(group)
                    group = 0
                }
                else -> return null
            }
        }
        if (group == 0) return null
        groups.add(group)
        val number = digits.toString()
        if (number.length !in 13..19 || !luhn(number) || !isKnownCardRange(number) || isRepeated(number)) return null
        val grouped = groups.size > 1
        if ((requireGrouping || grouped) && !isCardGrouping(groups)) return null
        return number
    }

    private fun isCardGrouping(groups: List<Int>): Boolean {
        if (groups.size < 3) return false
        if (groups == listOf(4, 6, 5) || groups == listOf(4, 6, 4)) return true
        val allButLast = groups.subList(0, groups.size - 1)
        return allButLast.all { it == 4 } && groups.last() in 1..4 && groups.size <= 5
    }

    /** Issuer ranges of the major networks (ISO/IEC 7812 IINs published by each brand). */
    private fun isKnownCardRange(number: String): Boolean {
        val length = number.length
        val p2 = number.substring(0, 2).toInt()
        val p3 = number.substring(0, 3).toInt()
        val p4 = number.substring(0, 4).toInt()
        val p6 = number.substring(0, 6).toInt()
        return when {
            number[0] == '4' -> length == 13 || length == 16 || length == 19 // Visa
            p2 in 51..55 || p4 in 2221..2720 -> length == 16 // Mastercard
            p2 == 34 || p2 == 37 -> length == 15 // American Express
            p4 == 6011 || p3 in 644..649 || p2 == 65 || p6 in 622126..622925 -> length in 16..19 // Discover
            p4 in 3528..3589 -> length in 16..19 // JCB
            p3 in 300..305 || p4 == 3095 || p2 == 36 || p2 == 38 || p2 == 39 -> length in 14..19 // Diners Club
            p2 == 62 -> length in 16..19 // UnionPay
            p4 in maestroPrefixes -> length in 13..19 // Maestro
            else -> false
        }
    }

    fun luhn(digits: String): Boolean {
        var sum = 0
        var double = false
        for (i in digits.length - 1 downTo 0) {
            var d = digits[i] - '0'
            if (double) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            double = !double
        }
        return sum % 10 == 0
    }

    /** A decimal coordinate with at least 2 fractional digits, |value| ≤ [limit], not 0. */
    private fun coordinate(value: String, limit: Double): Double? {
        val text = value.trim()
        if (text.scanDecimal(0, minDecimals = 2) != text.length) return null
        return text.toDoubleOrNull()?.takeIf { abs(it) <= limit && it != 0.0 }
    }

    /** A whole "lat,lng" (or GeoJSON-order "lng,lat") value; null unless both parts are plausible. */
    private fun coordinatePair(value: String, minDecimals: Int): Pair<Double, Double>? {
        val text = value.trim()
        val (lat, lon, end) = text.coordinatePairAt(0, minDecimals) ?: return null
        return if (end == text.length) lat to lon else null
    }

    /** Parses "a,b" at [start] as latitude/longitude in either order: (latitude, longitude, end) or null. */
    private fun String.coordinatePairAt(start: Int, minDecimals: Int): Triple<Double, Double, Int>? {
        val firstEnd = scanDecimal(start, minDecimals)
        if (firstEnd < 0) return null
        var p = firstEnd
        while (p < length && this[p] == ' ') p++
        if (p >= length || this[p] != ',') return null
        p++
        while (p < length && this[p] == ' ') p++
        val secondEnd = scanDecimal(p, minDecimals)
        if (secondEnd < 0) return null
        val a = substring(start, firstEnd).toDoubleOrNull() ?: return null
        val b = substring(p, secondEnd).toDoubleOrNull() ?: return null
        if (a == 0.0 && b == 0.0) return null
        return when {
            abs(a) <= 90.0 && abs(b) <= 180.0 -> Triple(first = a, second = b, third = secondEnd)
            abs(b) <= 90.0 && abs(a) <= 180.0 -> Triple(first = b, second = a, third = secondEnd)
            else -> null
        }
    }

    /** End index of "[+-]d{1,3}.d{minDecimals,}" at [start] (not followed by another digit), or -1. */
    private fun String.scanDecimal(start: Int, minDecimals: Int): Int {
        var p = start
        if (p < length && (this[p] == '-' || this[p] == '+')) p++
        val intStart = p
        while (p < length && this[p] in '0'..'9' && p - intStart < 4) p++
        val intDigits = p - intStart
        if (intDigits !in 1..3 || p >= length || this[p] != '.') return -1
        p++
        val fracStart = p
        while (p < length && this[p] in '0'..'9' && p - fracStart < 16) p++
        if (p - fracStart < minDecimals) return -1
        if (p < length && this[p] in '0'..'9') return -1
        return p
    }

    private fun round1(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    // ── Shape rules over free text ──────────────────────────────────────────

    /** Runs every shape rule over [text]; [digitRules] enables the E.164, card and coordinate rules. */
    fun PiiCollector.Site.scanText(text: String, digitRules: Boolean) {
        scanEmails(text)
        scanJwts(text)
        if (digitRules) {
            scanE164(text)
            scanGroupedCards(text)
            scanCoordinatePairs(text)
        }
    }

    private fun isEmailLocalChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '_' || c == '%' || c == '+' || c == '-'

    private fun isDomainChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '.' || c == '-'

    private fun PiiCollector.Site.scanEmails(text: String) {
        var at = text.indexOf('@')
        while (at >= 0 && !isFull) {
            var s = at
            while (s > 0 && at - s < 64 && isEmailLocalChar(text[s - 1])) s--
            while (s < at && text[s] == '.') s++
            var e = at + 1
            while (e < text.length && e - at <= 253 && isDomainChar(text[e])) e++
            while (e > at + 1 && (text[e - 1] == '.' || text[e - 1] == '-')) e--
            val email = text.emailAt(start = s, at = at, end = e)
            if (email != null) {
                report(PiiType.EMAIL, redactEmail(email))
                at = text.indexOf('@', e)
            } else {
                at = text.indexOf('@', at + 1)
            }
        }
    }

    /** The address `this[start until end)` with '@' at [at], or null unless it is a plausible e-mail. */
    private fun String.emailAt(start: Int, at: Int, end: Int): String? {
        if (at - start !in 1..64 || this[at - 1] == '.') return null
        val labels = substring(at + 1, end).split('.')
        val badLabel = labels.any { it.isEmpty() || it.length > 63 || it.startsWith('-') || it.endsWith('-') }
        if (labels.size < 2 || badLabel) return null
        val tld = labels.last()
        if (tld.length !in 2..24 || !tld.all { it in 'a'..'z' || it in 'A'..'Z' }) return null
        if (tld.lowercase(Locale.ROOT) in fileExtensions) return null
        return substring(start, end)
    }

    private fun PiiCollector.Site.scanJwts(text: String) {
        var i = text.indexOf("eyJ")
        while (i >= 0 && !isFull) {
            val end = text.jwtEnd(i)
            if (end > 0 && (i == 0 || !isBase64UrlChar(text[i - 1]))) {
                report(PiiType.AUTH_TOKEN, redactToken(text.substring(i, end)))
                i = text.indexOf("eyJ", end)
            } else {
                i = text.indexOf("eyJ", i + 3)
            }
        }
    }

    /** End of a JWS compact token (base64url header.payload.signature, JSON header and payload) at [start], or -1. */
    private fun String.jwtEnd(start: Int): Int {
        var p = start
        var segments = 1
        var segmentLength = 0
        while (p < length && p - start < MAX_TOKEN_LENGTH) {
            val c = this[p]
            if (c == '.') {
                if (segmentLength < 8 && segments < 3) return -1
                if (segments == 3) break
                segments++
                segmentLength = 0
                if (segments == 2 && !startsWith("eyJ", p + 1)) return -1
            } else if (isBase64UrlChar(c)) {
                segmentLength++
            } else {
                break
            }
            p++
        }
        return if (segments == 3) p else -1
    }

    private fun isBase64UrlChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'

    /** "+" then 10–15 digits with a non-zero country code, not part of a longer token. */
    private fun PiiCollector.Site.scanE164(text: String) {
        var i = text.indexOf('+')
        while (i >= 0 && !isFull) {
            val before = if (i > 0) text[i - 1] else ' '
            var e = i + 1
            while (e < text.length && text[e] in '0'..'9' && e - i <= 16) e++
            val count = e - i - 1
            val after = if (e < text.length) text[e] else ' '
            val bounded = !before.isLetterOrDigit() && !after.isLetterOrDigit() && after != '.'
            if (bounded && count in 10..15 && text[i + 1] != '0') {
                val digits = text.substring(i + 1, e)
                if (!isRepeated(digits)) report(PiiType.PHONE_NUMBER, redactDigits(digits, keep = 2))
            }
            i = text.indexOf('+', i + 1)
        }
    }

    private fun PiiCollector.Site.scanGroupedCards(text: String) {
        var i = 0
        while (i < text.length && !isFull) {
            if (text[i] !in '0'..'9' || (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] == '-'))) {
                i++
                continue
            }
            var e = i
            while (e < text.length && e - i < 24 && (text[e] in '0'..'9' || text[e] == ' ' || text[e] == '-')) e++
            while (e > i && (text[e - 1] == ' ' || text[e - 1] == '-')) e--
            val attached = e < text.length && text[e].isLetterOrDigit()
            val digits = if (attached) null else cardDigits(text.substring(i, e), requireGrouping = true)
            if (digits != null) report(PiiType.CARD_NUMBER, redactDigits(digits, keep = 4))
            i = maxOf(e, i + 1)
        }
    }

    private fun PiiCollector.Site.scanCoordinatePairs(text: String) {
        var dot = text.indexOf('.')
        while (dot >= 0 && !isFull) {
            var s = dot
            while (s > 0 && dot - s < 3 && text[s - 1] in '0'..'9') s--
            if (s > 0 && (text[s - 1] == '-' || text[s - 1] == '+')) s--
            val boundary = s == 0 || !(text[s - 1].isLetterOrDigit() || text[s - 1] == '.')
            val pair = if (boundary && s < dot) text.coordinatePairAt(s, minDecimals = 4) else null
            if (pair != null) {
                val (lat, lon, end) = pair
                report(PiiType.LOCATION, "≈ ${round1(lat)}, ${round1(lon)}")
                dot = text.indexOf('.', end)
            } else {
                dot = text.indexOf('.', dot + 1)
            }
        }
    }

    // ── Redaction ───────────────────────────────────────────────────────────

    /** `jane.doe@gmail.com` → `j•••@g•••.com`. */
    private fun redactEmail(email: String): String {
        val domain = email.substring(email.lastIndexOf('@') + 1)
        return "${email[0]}•••@${domain[0]}•••.${domain.substringAfterLast('.')}"
    }

    /** Keeps only the last [keep] digits: `•••• 4242`. */
    private fun redactDigits(digits: String, keep: Int): String = "$BULLETS ${digits.takeLast(keep)}"

    /** `eyJhbGciOi…` → `eyJ… (812 chars)`; short values show no characters at all. */
    fun redactToken(token: String): String =
        if (token.length >= 12) "${token.take(3)}… (${token.length} chars)" else "$BULLETS (${token.length} chars)"

    /** Keeps the first four hex digits of a UUID: `3840••••-••••-••••-••••-••••••••••••`. */
    private fun redactUuid(uuid: String): String = uuid.take(4) + "••••-••••-••••-••••-••••••••••••"

    private fun redactId(value: String): String {
        val prefix = if (value.length >= 12) value.take(4) else ""
        return "$prefix$BULLETS (${value.length} chars)"
    }

    /** Credentials never show any character or their length. */
    fun redactSecret(): String = "••••••••"
}
