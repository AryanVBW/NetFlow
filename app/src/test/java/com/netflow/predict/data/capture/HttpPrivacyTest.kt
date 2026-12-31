package com.netflow.predict.data.capture

import com.netflow.predict.engine.dpi.PiiFinding
import com.netflow.predict.engine.dpi.PiiType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpPrivacyTest {

    private val mask = HttpPathRedactor.MASK

    @Test
    fun `query values are masked and names kept`() {
        assertEquals("/collect?email=$mask&lat=$mask&v=$mask", HttpPathRedactor.redact("/collect?email=a.b@example.com&lat=37.77&v=2"))
    }

    @Test
    fun `empty values and bare flags stay readable`() {
        assertEquals("/search?q=&debug", HttpPathRedactor.redact("/search?q=&debug"))
    }

    @Test
    fun `personal-looking path segments are masked`() {
        assertEquals("/users/$mask/profile", HttpPathRedactor.redact("/users/john.doe@example.com/profile"))
        assertEquals("/users/$mask/profile", HttpPathRedactor.redact("/users/john.doe%40example.com/profile"))
        assertEquals("/orders/$mask", HttpPathRedactor.redact("/orders/4111111111111111"))
        assertEquals("/device/$mask", HttpPathRedactor.redact("/device/123e4567-e89b-12d3-a456-426614174000"))
        assertEquals("/t/$mask", HttpPathRedactor.redact("/t/9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"))
    }

    @Test
    fun `ordinary paths are unchanged`() {
        assertEquals("/", HttpPathRedactor.redact("/"))
        assertEquals("/images/logo-2024.png", HttpPathRedactor.redact("/images/logo-2024.png"))
        assertEquals(
            "/news/how-to-keep-your-phone-private-on-public-networks",
            HttpPathRedactor.redact("/news/how-to-keep-your-phone-private-on-public-networks"),
        )
        assertEquals("*", HttpPathRedactor.redact("*"))
    }

    @Test
    fun `absolute-form targets keep only path and masked query`() {
        assertEquals("/a/b?x=$mask", HttpPathRedactor.redact("http://proxy.example.com:8080/a/b?x=1"))
        assertEquals("/", HttpPathRedactor.redact("http://example.com"))
        assertEquals("/?id=$mask", HttpPathRedactor.redact("http://example.com?id=5"))
    }

    @Test
    fun `fragments are dropped and output is bounded`() {
        assertEquals("/page", HttpPathRedactor.redact("/page#section"))
        val long = "/" + "a".repeat(5_000)
        assertTrue(HttpPathRedactor.redact(long).length <= 2_048)
    }

    @Test
    fun `findings round trip through the stored json`() {
        val findings = listOf(
            PiiFinding(PiiType.EMAIL, "query parameter 'email'", "j•••@g•••.com"),
            PiiFinding(PiiType.LOCATION, "JSON body field 'lat'", "lat ≈ 37.8"),
        )
        val decoded = PiiFindingCodec.decode(PiiFindingCodec.encode(findings))
        assertEquals(listOf(PiiType.EMAIL, PiiType.LOCATION), decoded.map { it.type })
        assertEquals("j•••@g•••.com", decoded[0].sample)
        assertEquals("JSON body field 'lat'", decoded[1].location)
    }

    @Test
    fun `malformed or unknown stored findings never throw`() {
        assertTrue(PiiFindingCodec.decode(null).isEmpty())
        assertTrue(PiiFindingCodec.decode("not json").isEmpty())
        assertTrue(PiiFindingCodec.decode("{\"a\":1}").isEmpty())
        val unknown = PiiFindingCodec.decode("[{\"type\":\"FUTURE_TYPE\",\"location\":\"x\",\"sample\":\"y\"}, 5]")
        assertEquals(1, unknown.size)
        assertEquals(null, unknown[0].type)
        assertEquals("[]", PiiFindingCodec.encode(emptyList()))
    }

    @Test
    fun `stored samples are capped in length`() {
        val encoded = PiiFindingCodec.encode(listOf(PiiFinding(PiiType.AUTH_TOKEN, "header 'Authorization'", "x".repeat(1_000))))
        assertFalse(PiiFindingCodec.decode(encoded)[0].sample.length > 200)
    }
}
