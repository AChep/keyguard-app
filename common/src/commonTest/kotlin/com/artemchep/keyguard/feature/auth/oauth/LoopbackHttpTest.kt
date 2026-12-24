package com.artemchep.keyguard.feature.auth.oauth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoopbackHttpTest {
    @Test
    fun `a complete request has its method and target and host and decoded query`() {
        val request = parseLoopbackRequest(
            listOf(
                "GET /s1/done?id=f1&name=My%20vault.kdbx HTTP/1.1",
                "host: 127.0.0.1:5000",
                "Accept: */*",
            ).joinToString("\r\n", postfix = "\r\n\r\n"),
        )

        assertNotNull(request)
        assertEquals("GET", request.method)
        assertEquals("/s1/done", request.path)
        assertEquals(mapOf("id" to "f1", "name" to "My vault.kdbx"), request.query)
        assertTrue(request.isFor("http://127.0.0.1:5000"))
        assertFalse(request.isFor("http://127.0.0.1:5001"))
    }

    @Test
    fun `an incomplete or malformed request is null`() {
        assertNull(parseLoopbackRequest("GET / HTTP/1.1\r\nHost: 127.0.0.1:5000\r\n"))
        assertNull(parseLoopbackRequest("GET\r\n\r\n"))
        assertNull(parseLoopbackRequest("GET http://example.com/ HTTP/1.1\r\n\r\n"))
    }

    @Test
    fun `a request without a host is for no origin`() {
        val request = parseLoopbackRequest("GET / HTTP/1.1\r\n\r\n")

        assertNotNull(request)
        assertFalse(request.isFor("http://127.0.0.1:5000"))
    }

    @Test
    fun `a response has its status and headers and body`() {
        val response = LoopbackHttpResponse(status = 302, location = "app:/done", body = "ok".encodeToByteArray())

        assertEquals(
            listOf(
                "HTTP/1.1 302 Found",
                "Content-Type: text/plain; charset=utf-8",
                "Cache-Control: no-store",
                "Location: app:/done",
                "Connection: close",
                "Content-Length: 2",
                "",
                "ok",
            ).joinToString("\r\n"),
            response.encode().decodeToString(),
        )
    }
}
