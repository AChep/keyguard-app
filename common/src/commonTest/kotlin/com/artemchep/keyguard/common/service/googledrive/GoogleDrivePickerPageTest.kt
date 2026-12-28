package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.feature.auth.oauth.LoopbackExchange
import com.artemchep.keyguard.feature.auth.oauth.parseLoopbackRequest
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoogleDrivePickerPageTest {
    private val origin = "http://127.0.0.1:5000"

    private val handler = googleDrivePickerHandler(
        secret = "s3cret",
        page = GoogleDrivePickerPage(
            accessToken = "token</script>1",
            apiKey = "key1",
            appId = "123",
            texts = GoogleDrivePickerTexts(
                title = "Choose <a> database",
                loading = "Loading",
                done = "Return to Keyguard",
                failed = "It failed",
            ),
        ),
    )

    private fun get(target: String, host: String = "127.0.0.1:5000"): LoopbackExchange<GoogleDrivePickerOutcome> {
        val request = listOf("GET $target HTTP/1.1", "Host: $host")
            .joinToString("\r\n", postfix = "\r\n\r\n")
        return handler.handle(parseLoopbackRequest(request), origin)
    }

    private val LoopbackExchange<*>.text get() = response.body.decodeToString()

    @Test
    fun `the page is served only at the secret path`() {
        val page = get("/s3cret?close=app:/picker")

        assertEquals(200, page.response.status)
        assertNull(page.result)
        assertTrue(""""appId":"123"""" in page.text)
        assertTrue(""""done":"/s3cret/done"""" in page.text)
        assertEquals(404, get("/other").response.status)
        assertEquals(404, get("/").response.status)
    }

    @Test
    fun `the page escapes its data`() {
        val page = get("/s3cret")

        assertFalse("Choose <a> database" in page.text)
        assertTrue(""""title":"Choose \u003ca> database"""" in page.text)
        assertTrue("<title>Choose &lt;a&gt; database</title>" in page.text)
    }

    @Test
    fun `the page does not hold the token`() {
        // Some URL openers fetch the page before the browser does.
        repeat(2) {
            val page = get("/s3cret")

            assertEquals(200, page.response.status)
            assertFalse("token</script>1" in page.text)
            assertFalse("token\\u003c/script>1" in page.text)
            assertTrue(""""tokenPath":"/s3cret/token"""" in page.text)
        }
        assertEquals(200, get("/s3cret/token").response.status)
    }

    @Test
    fun `the token is served once`() {
        val first = get("/s3cret/token")

        assertEquals(200, first.response.status)
        assertEquals("application/json", first.response.contentType)
        assertTrue("Cache-Control: no-store\r\n" in first.response.encode().decodeToString())
        assertNull(first.result)
        val json = Json.parseToJsonElement(first.text).jsonObject
        assertEquals("token</script>1", json["token"]?.jsonPrimitive?.content)

        val second = get("/s3cret/token")
        assertEquals(410, second.response.status)
        assertFalse("token</script>1" in second.text)
        assertNull(second.result)
    }

    @Test
    fun `a wrong secret or host neither gets nor uses up the token`() {
        val post = parseLoopbackRequest(
            listOf("POST /s3cret/token HTTP/1.1", "Host: 127.0.0.1:5000")
                .joinToString("\r\n", postfix = "\r\n\r\n"),
        )
        listOf(
            get("/other/token"),
            get("/s3cret/token/"),
            get("/token"),
            get("/s3cret/token", host = "evil.example:5000"),
            get("/s3cret/token", host = "127.0.0.1:5001"),
            handler.handle(post, origin),
        ).forEach { refused ->
            assertTrue(refused.response.status in 400..499, refused.response.status.toString())
            assertFalse("token</script>1" in refused.text)
        }

        val token = get("/s3cret/token")
        assertEquals(200, token.response.status)
        assertTrue("token</script>1" in token.text)
    }

    @Test
    fun `the page fails when the picker or the token request fails`() {
        val page = get("/s3cret").text

        assertTrue(Regex("""action === google\.picker\.Action\.ERROR\)\s*\{\s*fail\(\);""").containsMatchIn(page))
        assertTrue("fetch(CONFIG.tokenPath" in page)
        assertTrue(".catch(fail)" in page)
    }

    @Test
    fun `the page fails when Google's script or its Picker module stalls`() {
        val page = get("/s3cret").text

        assertTrue("\"loadTimeout\":30000" in page)
        // The timer is armed before Google's script loads, and holds until the module load takes over.
        val timer = page.indexOf("const loadTimer = setTimeout(fail, CONFIG.loadTimeout);")
        val api = page.indexOf("""<script async src="https://apis.google.com/js/api.js"""")
        assertTrue(timer in 0..<api)
        val load = Regex("""gapi\.load\('picker', \{[^}]*timeout: CONFIG\.loadTimeout, ontimeout: fail\}\);""")
            .find(page)
        assertNotNull(load)
        assertTrue(page.indexOf("clearTimeout(loadTimer);") > load.range.last)
        // A late callback can not report a second outcome.
        val guard = Regex("""function finish\(params\) \{\s*if \(finished\) return;\s*finished = true;""")
        assertTrue(guard.containsMatchIn(page))
    }

    @Test
    fun `a request for another host or a malformed one is refused`() {
        assertEquals(400, get("/s3cret", host = "evil.example:5000").response.status)
        val otherPort = get("/s3cret/done?id=f1&name=a.kdbx", host = "127.0.0.1:5001")
        assertEquals(400, otherPort.response.status)
        assertNull(otherPort.result)
        val malformed = handler.handle(parseLoopbackRequest("GET /s3cret HTTP/1.1\r\n"), origin)
        assertEquals(400, malformed.response.status)
    }

    @Test
    fun `a pick is reported with its file`() {
        val done = get("/s3cret/done?id=f1&name=My%20vault.kdbx")

        assertEquals(GoogleDrivePickerOutcome.Picked(fileId = "f1"), done.result)
        assertEquals(200, done.response.status)
        assertTrue("Return to Keyguard" in done.text)
    }

    @Test
    fun `a cancel and a failure are reported`() {
        assertEquals(GoogleDrivePickerOutcome.Cancelled, get("/s3cret/done?cancel=1").result)
        val failed = get("/s3cret/done?error=1")
        assertEquals(GoogleDrivePickerOutcome.Failed, failed.result)
        assertTrue("It failed" in failed.text)
    }

    @Test
    fun `a done request without an outcome is refused`() {
        val done = get("/s3cret/done?id=&name=a.kdbx")

        assertEquals(400, done.response.status)
        assertNull(done.result)
    }

    @Test
    fun `the reply redirects only to an app scheme`() {
        val closed = get("/s3cret/done?cancel=1&close=com.example.app:/oauth2redirect")
        assertEquals(302, closed.response.status)
        assertEquals("com.example.app:/oauth2redirect", closed.response.location)

        listOf("https://example.com/", "javascript:/alert(1)", "data:/text", "app:/x y").forEach { close ->
            val done = get("/s3cret/done?cancel=1&close=${close.encodeURLParameter()}")
            assertEquals(200, done.response.status, close)
            assertNull(done.response.location, close)
        }
    }
}
