package com.netflow.predict.engine.dpi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Random

class SensitiveDataScannerTest {

    private val jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9." +
        "eyJzdWIiOiIxMjM0NTY3ODkwIiwibmFtZSI6IkpvaG4gRG9lIiwiaWF0IjoxNTE2MjM5MDIyfQ." +
        "SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"

    // ── E-mail ──────────────────────────────────────────────────────────────

    @Test
    fun `finds an e-mail address in a query parameter`() {
        val findings = scanGet("/?email=a.b@example.com")
        assertEquals(listOf(finding(PiiType.EMAIL, "query parameter 'email'" to "a•••@e•••.com")), findings)
    }

    @Test
    fun `finds percent-encoded e-mail addresses in the path and in headers`() {
        val path = scanGet("/api/v1/users/jane.doe%40gmail.com/profile")
        assertEquals(listOf(finding(PiiType.EMAIL, "URL path" to "j•••@g•••.com")), path)
        val header = scanGet("/", "From" to "ops@company.example")
        assertEquals(PiiType.EMAIL, header.single().type)
        assertEquals("header 'From'", header.single().location)
    }

    @Test
    fun `ignores e-mail lookalikes`() {
        val lookalikes = listOf(
            "/img/icon@2x.png", "/a?u=user@localhost", "/a?x=a@b.c", "/a?x=@example.com", "/a?x=a@-b.com",
        )
        lookalikes.forEach {
            assertEquals(it, emptyList<PiiFinding>(), scanGet(it))
        }
    }

    // ── Phone ───────────────────────────────────────────────────────────────

    @Test
    fun `finds phone numbers with key context or E164 format`() {
        assertEquals(
            finding(PiiType.PHONE_NUMBER, "query parameter 'phone'" to "•••• 71"),
            scanGet("/otp?phone=%2B1%20(415)%20555-2671").single(),
        )
        assertEquals(PiiType.PHONE_NUMBER, scanJson("""{"user":{"mobileNumber":"4155552671"}}""").single().type)
        assertEquals(PiiType.PHONE_NUMBER, scanBody("text/plain", "call me at +442071838750 tomorrow").single().type)
    }

    @Test
    fun `ignores numbers without phone context`() {
        assertEquals(emptyList<PiiFinding>(), scanGet("/a?id=4155552671&ts=1735600000000"))
        assertEquals(emptyList<PiiFinding>(), scanGet("/a?phone=1&mobile=true"))
        assertEquals(emptyList<PiiFinding>(), scanBody("text/plain", "version 1.0+20240101 build+1234567890123x"))
    }

    // ── Cards and IMEI ──────────────────────────────────────────────────────

    @Test
    fun `finds card numbers by key or grouping with Luhn and brand checks`() {
        assertEquals(
            finding(PiiType.CARD_NUMBER, "form field 'card[number]'" to "•••• 4242"),
            scanForm("card[number]=4242424242424242&card[cvc]=123").single(),
        )
        assertEquals(PiiType.CARD_NUMBER, scanBody("text/plain", "pay with 4111 1111 1111 1111 now").single().type)
        assertEquals(PiiType.CARD_NUMBER, scanBody("text/plain", "amex 3782-822463-10005.").single().type)
    }

    @Test
    fun `ignores card lookalikes`() {
        assertEquals(emptyList<PiiFinding>(), scanForm("card_number=4242424242424241")) // fails Luhn
        assertEquals(emptyList<PiiFinding>(), scanForm("order_id=4242424242424242")) // no context, no grouping
        assertEquals(emptyList<PiiFinding>(), scanForm("cc=9999999999999995")) // no known brand
        assertEquals(emptyList<PiiFinding>(), scanBody("text/plain", "ref 4111 1111 1111 1112")) // fails Luhn
    }

    @Test
    fun `finds IMEI only with key context and valid check digit`() {
        val imei = scanGet("/r?imei=490154203237518").single()
        assertEquals(finding(PiiType.IMEI, "query parameter 'imei'" to "•••• 18"), imei)
        assertEquals(emptyList<PiiFinding>(), scanGet("/r?imei=490154203237519"))
        assertEquals(emptyList<PiiFinding>(), scanGet("/r?code=490154203237518"))
    }

    // ── Identifiers ─────────────────────────────────────────────────────────

    @Test
    fun `finds advertising IDs but not zeroed or unrelated UUIDs`() {
        val finding = scanGet("/t?gaid=38400000-8cf0-11bd-b23e-10b96e40000d").single()
        assertEquals(PiiType.ADVERTISING_ID, finding.type)
        assertEquals("3840••••-••••-••••-••••-••••••••••••", finding.redactedSample)
        assertEquals(emptyList<PiiFinding>(), scanGet("/t?idfa=00000000-0000-0000-0000-000000000000"))
        assertEquals(emptyList<PiiFinding>(), scanGet("/t?request_id=38400000-8cf0-11bd-b23e-10b96e40000d"))
        val json = scanJson("""{"advertising_id":"38400000-8cf0-11bd-b23e-10b96e40000d"}""")
        assertEquals(PiiType.ADVERTISING_ID, json.single().type)
    }

    @Test
    fun `finds device identifiers with id-like values`() {
        assertEquals(PiiType.DEVICE_ID, scanGet("/c?android_id=9774d56d682e549c").single().type)
        assertEquals(PiiType.DEVICE_ID, scanGet("/c", "X-Device-ID" to "a1b2c3d4e5f60718").single().type)
        assertEquals(PiiType.DEVICE_ID, scanGet("/c?mac=3c:5a:b4:12:34:56").single().type)
        assertEquals(emptyList<PiiFinding>(), scanGet("/c?device_id=unknown&mac=02:00:00:00:00:00&serial=abc"))
    }

    // ── Location ────────────────────────────────────────────────────────────

    @Test
    fun `reports one location per source with coarse samples`() {
        assertEquals(
            listOf(finding(PiiType.LOCATION, "query parameter 'lat'" to "lat ≈ 37.8")),
            scanGet("/weather?lat=37.7749&lon=-122.4194"),
        )
        assertEquals(
            listOf(finding(PiiType.LOCATION, "JSON body field 'lat'" to "lat ≈ 37.8")),
            scanJson("""{"location":{"lat":37.77493,"lng":-122.41942}}"""),
        )
        val geoJson = scanJson("""{"geometry":{"coordinates":[-122.4194,37.7749]}}""")
        assertEquals("≈ 37.8, -122.4", geoJson.single().redactedSample)
        assertEquals("≈ 37.8, -122.4", scanGet("/m?ll=37.7749,-122.4194").single().redactedSample)
        assertEquals(PiiType.LOCATION, scanBody("text/plain", "pos: 37.774929, -122.419416;").single().type)
    }

    @Test
    fun `ignores imprecise or impossible coordinates`() {
        assertEquals(emptyList<PiiFinding>(), scanGet("/w?lat=0&lon=0.0&latitude=37&lng=500.1234"))
        assertEquals(emptyList<PiiFinding>(), scanBody("text/plain", "versions 1.2345, 6.7 and 12.34,56.78"))
    }

    // ── Credentials, tokens, cookies ────────────────────────────────────────

    @Test
    fun `finds credentials in forms, multipart, Basic auth and URL userinfo`() {
        val form = scanForm("username=jane&password=hunter2&remember=true")
        assertEquals(listOf(finding(PiiType.CREDENTIALS, "form field 'password'" to "••••••••")), form)
        assertEquals(PiiType.CREDENTIALS, scanForm("pin=1234").single().type)
        assertEquals(emptyList<PiiFinding>(), scanForm("password=&pin=true&pass=no"))
        val basic = scanGet("/", "Authorization" to "Basic dXNlcjpwYXNzd29yZA==").single()
        assertEquals(finding(PiiType.CREDENTIALS, "header 'Authorization'" to "Basic ••••••••"), basic)
        val userinfo = scan(get("http://bob:s3cret@proxy.example/x"), null).single()
        assertEquals(finding(PiiType.CREDENTIALS, "URL userinfo" to "••••••••"), userinfo)

        val boundary = "----WebKitFormBoundary7MA4YWxkTrZu0gW"
        val multipart = "--$boundary\r\nContent-Disposition: form-data; name=\"login\"\r\n\r\njane\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"password\"\r\n\r\ncorrect horse\r\n" +
            "--$boundary\r\nContent-Disposition: form-data; name=\"avatar\"; filename=\"a.txt\"\r\n\r\npassword=x\r\n" +
            "--$boundary--\r\n"
        val parts = scanBody("multipart/form-data; boundary=$boundary", multipart)
        assertEquals(listOf(finding(PiiType.CREDENTIALS, "multipart field 'password'" to "••••••••")), parts)
    }

    @Test
    fun `finds bearer tokens, token parameters and JWTs`() {
        assertEquals(
            finding(PiiType.AUTH_TOKEN, "header 'Authorization'" to "Bearer eyJ… (${jwt.length} chars)"),
            scanGet("/", "Authorization" to "Bearer $jwt").single(),
        )
        val accessToken = "ya29.a0AfH6SMBx3kq2T8yZ1vQ9wE4rU7iO0pLm"
        val tokenFinding = scanGet("/cb?access_token=$accessToken").single()
        assertEquals("ya2… (${accessToken.length} chars)", tokenFinding.redactedSample)
        assertEquals(PiiType.AUTH_TOKEN, scanGet("/", "X-Api-Key" to "AKIA1234567890ABCDEF").single().type)
        assertEquals(PiiType.AUTH_TOKEN, scanBody("text/plain", "token=$jwt").single().type)
        val notAuth = scanGet("/x?csrf_token=abcdef0123456789abcd&next_page_token=abcdef0123456789abcd")
        assertEquals(emptyList<PiiFinding>(), notAuth)
        assertEquals(emptyList<PiiFinding>(), scanGet("/x?token=short&auth=true"))
    }

    @Test
    fun `marks truncated authorization headers`() {
        val token = "a1".repeat(400)
        val value = ("Bearer $token").take(HttpRequestParser.MAX_HEADER_VALUE_LENGTH)
        assertEquals("Bearer a1a… (505+ chars)", scanGet("/", "Authorization" to value).single().redactedSample)
    }

    @Test
    fun `finds session cookies only`() {
        val findings = scanGet(
            "/",
            "Cookie" to "_ga=GA1.2.1234567890.1735600000; PHPSESSID=0123456789abcdef0123456789; theme=dark; " +
                "csrftoken=abcdefghijklmnop",
        )
        val expected = finding(PiiType.SESSION_COOKIE, "cookie 'PHPSESSID'" to "PHPSESSID=•••• (26 chars)")
        assertEquals(listOf(expected), findings)
        listOf("JSESSIONID", "connect.sid", "laravel_session", "auth_token", "SID", "remember_token").forEach {
            assertTrue(it, SensitiveDataScanner.isSessionCookie(it))
        }
        listOf("_ga", "_gid", "AMP_TOKEN", "XSRF-TOKEN", "theme", "lang").forEach {
            assertFalse(it, SensitiveDataScanner.isSessionCookie(it))
        }
    }

    // ── Bodies, limits and redaction ────────────────────────────────────────

    @Test
    fun `reads JSON bodies including truncated ones`() {
        val json = """{"user":{"email":"jane@example.org","password":"pa55word","tags":["a","b"]},"note":"x"""
        val types = scanJson(json).map { it.type }.toSet()
        assertEquals(setOf(PiiType.EMAIL, PiiType.CREDENTIALS), types)
        assertEquals(PiiType.EMAIL, scanBody(null, """  [{"contact":"bob@example.net"}]""").single().type)
    }

    @Test
    fun `skips compressed and binary bodies`() {
        val request = post("/u", "Content-Type" to "application/json", "Content-Encoding" to "gzip")
        assertEquals(emptyList<PiiFinding>(), scan(request, """{"email":"a@example.com"}""".toByteArray()))
        val binary = ByteArray(400) { (it % 7).toByte() } + "jane@example.org".toByteArray()
        assertEquals(emptyList<PiiFinding>(), scan(post("/u", "Content-Type" to "application/octet-stream"), binary))
    }

    @Test
    fun `scans form bodies without a content type and only the first 16 KB`() {
        assertEquals(PiiType.EMAIL, scan(post("/f"), "a=1&email=x.y%40example.com".toByteArray()).single().type)
        val padding = ByteArray(SensitiveDataScanner.MAX_BODY_BYTES) { 'a'.code.toByte() }
        val late = padding + " jane@example.org".toByteArray()
        assertEquals(emptyList<PiiFinding>(), scan(post("/f", "Content-Type" to "text/plain"), late))
    }

    @Test
    fun `deduplicates repeated values and caps the number of findings`() {
        val request = post("/?email=jane@example.org", "Content-Type" to "text/plain")
        val repeated = scan(request, "jane@example.org".toByteArray())
        assertEquals(1, repeated.size)
        assertEquals(1, scanBody("text/plain", "a1@example.com and a2@example.com").size) // one per type and location
        assertEquals(1, scanJson("""{"from":"user1@example.com","to":"user2@example.com"}""").size) // same sample
        val many = (0 until 100).joinToString(",", "{", "}") {
            "\"e$it\":\"${'a' + it % 26}x@${'a' + it / 26}y.com\""
        }
        assertEquals(SensitiveDataScanner.MAX_FINDINGS, scanJson(many).size)
    }

    @Test
    fun `locations never echo personal data in field names`() {
        val finding = scanJson("""{"jane@example.org":{"password":"x1"}, "4155552671234":"jane@example.org"}""")
        finding.forEach { assertFalse(it.location, it.location.contains("jane") || it.location.contains("4155552671")) }
        assertEquals("…", SensitiveDataScanner.displayKey("a@b.c"))
    }

    @Test
    fun `redacted samples never contain the full value`() {
        val values = listOf(
            "a.b@example.com", "4155552671", "4242424242424242", "490154203237518",
            "38400000-8cf0-11bd-b23e-10b96e40000d", "9774d56d682e549c", "hunter2", jwt,
            "0123456789abcdef0123456789",
        )
        val query = "email=${values[0]}&phone=${values[1]}&cc=${values[2]}&imei=${values[3]}&gaid=${values[4]}" +
            "&android_id=${values[5]}&password=${values[6]}&access_token=${values[7]}"
        val findings = scan(get("/?$query", "Cookie" to "sessionid=${values[8]}"), null)
        assertEquals(9, findings.size)
        findings.forEach { finding ->
            values.forEach { assertFalse(finding.toString(), finding.redactedSample.contains(it)) }
        }
    }

    @Test
    fun `random requests never throw`() {
        val random = Random(23)
        val alphabet = "aZ09@.=&%+-_:;,{}[]\" \r\n\t/?#lat01234567.89eyJ"
        repeat(3_000) {
            val text = buildString { repeat(random.nextInt(400)) { append(alphabet[random.nextInt(alphabet.length)]) } }
            val bytes = ByteArray(random.nextInt(200)).also { random.nextBytes(it) }
            val type = contentTypes[it % contentTypes.size]
            val headers = listOfNotNull(
                type?.let { t -> "Content-Type" to t },
                "Cookie" to text.take(80),
                "Authorization" to text.take(30),
            )
            val req = post("/" + text.take(100), *headers.toTypedArray())
            try {
                scan(req, text.toByteArray() + bytes)
                scan(req, bytes)
            } catch (e: RuntimeException) {
                fail("threw $e for $text")
            }
        }
    }

    private val contentTypes = listOf(
        null, "application/json", "application/x-www-form-urlencoded", "multipart/form-data; boundary=a", "text/plain",
    )

    // ── Helpers ─────────────────────────────────────────────────────────────

    /** A finding of [type] at `where.first` with sample `where.second`. */
    private fun finding(type: PiiType, where: Pair<String, String>) =
        PiiFinding(type = type, location = where.first, redactedSample = where.second)

    private fun get(target: String, vararg headers: Pair<String, String>) = request("GET" to target, headers.toList())

    private fun post(target: String, vararg headers: Pair<String, String>) = request("POST" to target, headers.toList())

    private fun request(line: Pair<String, String>, headers: List<Pair<String, String>>) = HttpRequestInfo(
        method = line.first,
        target = line.second,
        version = "HTTP/1.1",
        host = "example.com",
        userAgent = null,
        contentType = headers.firstOrNull { it.first.equals("Content-Type", ignoreCase = true) }?.second,
        contentLength = null,
        isChunked = false,
        headers = headers,
        headerLength = 0,
    )

    private fun scan(request: HttpRequestInfo, body: ByteArray?): List<PiiFinding> =
        SensitiveDataScanner.scanRequest(request = request, body = body, bodyOffset = 0, bodyLength = body?.size ?: 0)

    private fun scanGet(target: String, vararg headers: Pair<String, String>) = scan(get(target, *headers), null)

    private fun scanBody(contentType: String?, body: String): List<PiiFinding> {
        val headers = listOfNotNull(contentType?.let { "Content-Type" to it }).toTypedArray()
        return scan(post("/submit", *headers), body.toByteArray())
    }

    private fun scanForm(body: String) = scanBody("application/x-www-form-urlencoded", body)

    private fun scanJson(body: String) = scanBody("application/json; charset=utf-8", body)
}
