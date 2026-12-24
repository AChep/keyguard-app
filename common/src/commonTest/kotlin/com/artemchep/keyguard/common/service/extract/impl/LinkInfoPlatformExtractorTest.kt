package com.artemchep.keyguard.common.service.extract.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LinkInfoPlatformExtractorTest {
    private val extractor = LinkInfoPlatformExtractor()

    @Test
    fun `handles always returns true`() {
        assertTrue(
            extractor.handles(
                DSecret.Uri(uri = "anything"),
            ),
        )
    }

    @Test
    fun `android fast path is case insensitive`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "AnDrOiDaPp://com.example.app"),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.Android>(result)

        assertEquals("com.example.app", platform.packageName)
    }

    @Test
    fun `ios fast path is case insensitive`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "IoSaPp://com.example.app"),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.IOS>(result)

        assertEquals("com.example.app", platform.bundleId)
    }

    @Test
    fun `explicit http stays unchanged`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "http://google.com/path"),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.Web>(result)

        assertEquals("http://google.com/path", platform.url.toString())
        assertEquals("http://google.com", platform.frontPageUrl.toString())
    }

    @Test
    fun `explicit https stays unchanged and front page strips path query and fragment`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "https://google.com/path?q=1#frag"),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.Web>(result)

        assertEquals("https://google.com/path?q=1#frag", platform.url.toString())
        assertEquals("https://google.com", platform.frontPageUrl.toString())
    }

    @Test
    fun `bare domain defaults to https`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "google.com"),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.Web>(result)

        assertEquals("https", platform.url.protocol.name)
        assertEquals("google.com", platform.url.host)
        assertEquals("https://google.com", platform.url.toString())
        assertEquals("https://google.com", platform.frontPageUrl.toString())
    }

    @Test
    fun `schemeless input is trimmed before https normalization`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(uri = "   google.com/path?q=1#frag   "),
        ).bind()
        val platform = assertIs<LinkInfoPlatform.Web>(result)

        assertEquals("https://google.com/path?q=1#frag", platform.url.toString())
        assertEquals("https://google.com", platform.frontPageUrl.toString())
    }

    @Test
    fun `regular expression match type always produces other`() = runTest {
        val result = extractor.extractInfo(
            DSecret.Uri(
                uri = "google.com",
                match = DSecret.Uri.MatchType.RegularExpression,
            ),
        ).bind()

        assertEquals(LinkInfoPlatform.Other, result)
    }

    @Test
    fun `non regex match types still use the string classifier`() = runTest {
        val matchTypes = listOf(
            null,
            DSecret.Uri.MatchType.Domain,
            DSecret.Uri.MatchType.Host,
            DSecret.Uri.MatchType.StartsWith,
            DSecret.Uri.MatchType.Exact,
            DSecret.Uri.MatchType.Never,
        )

        matchTypes.forEach { matchType ->
            val result = extractor.extractInfo(
                DSecret.Uri(
                    uri = "google.com",
                    match = matchType,
                ),
            ).bind()
            val platform = assertIs<LinkInfoPlatform.Web>(result)

            assertEquals("https://google.com", platform.url.toString())
        }
    }

    @Test
    fun `classifier url cases are parsed as web links`() = runTest {
        data class Case(
            val input: String,
            val expectedUrl: String,
            val expectedFrontPageUrl: String,
        )

        val cases = listOf(
            Case(
                input = "chrome://settings",
                expectedUrl = "chrome://settings",
                expectedFrontPageUrl = "chrome://settings",
            ),
            Case(
                input = "file:/tmp/example",
                expectedUrl = "file:///tmp/example",
                expectedFrontPageUrl = "file:///",
            ),
            Case(
                input = "mailto:test@example.com",
                expectedUrl = "mailto:test@example.com",
                expectedFrontPageUrl = "mailto:test@example.com",
            ),
            Case(
                input = "127.0.0.1",
                expectedUrl = "https://127.0.0.1",
                expectedFrontPageUrl = "https://127.0.0.1",
            ),
            Case(
                input = "[::1]:8443/path",
                expectedUrl = "https://[::1]:8443/path",
                expectedFrontPageUrl = "https://[::1]:8443",
            ),
            Case(
                input = "localhost",
                expectedUrl = "https://localhost",
                expectedFrontPageUrl = "https://localhost",
            ),
            Case(
                input = "localhost:8080/path",
                expectedUrl = "https://localhost:8080/path",
                expectedFrontPageUrl = "https://localhost:8080",
            ),
            Case(
                input = "example.com:8080/path",
                expectedUrl = "https://example.com:8080/path",
                expectedFrontPageUrl = "https://example.com:8080",
            ),
            Case(
                input = "example.co.uk/path",
                expectedUrl = "https://example.co.uk/path",
                expectedFrontPageUrl = "https://example.co.uk",
            ),
            Case(
                input = "devserver/path?x=1",
                expectedUrl = "https://devserver/path?x=1",
                expectedFrontPageUrl = "https://devserver",
            ),
        )

        cases.forEach { case ->
            val result = extractor.extractInfo(
                DSecret.Uri(uri = case.input),
            ).bind()
            val platform = assertIs<LinkInfoPlatform.Web>(result, case.input)

            assertEquals(case.expectedUrl, platform.url.toString(), case.input)
            assertEquals(case.expectedFrontPageUrl, platform.frontPageUrl.toString(), case.input)
        }
    }

    @Test
    fun `short mailto addresses have no separate front page`() = runTest {
        val result = extractor.extractInfo(DSecret.Uri(uri = "MAILTO:a@example.com")).bind()
        val platform = assertIs<LinkInfoPlatform.Web>(result)
        assertEquals("mailto:a@example.com", platform.url.toString())
        assertEquals(platform.url, platform.frontPageUrl)
    }

    @Test
    fun `bare hosts default to https and preserve the authority on the front page`() = runTest {
        val cases = listOf(
            "localhost:3000" to "",
            "nas:5001" to "",
            "nas:5001" to "/path?",
            "nas:1" to "",
            "пример.рф:8443" to "",
            "my_server.lan:8080" to "",
            "example.com:65535" to "/",
            "example.com:8443" to "?q=1",
            "example.com:8080" to "#section",
            "my-nas.lan:9443" to "/path?q=1#section",
            "192.168.1.1:8080" to "",
            "[::1]" to "",
            "[::1]" to "?q=1",
            "[::1]" to "#section",
            "[::ffff:192.168.1.1]" to "/path",
            "[::1]:8443" to "?q=1",
            "[::ffff:192.168.1.1]:8443" to "",
        )
        cases.forEach { (authority, suffix) ->
            val input = "$authority$suffix"
            val result = extractor.extractInfo(DSecret.Uri(uri = "  $input  ")).bind()
            val platform = assertIs<LinkInfoPlatform.Web>(result, input)

            assertEquals("https://$input", platform.url.toString(), input)
            assertEquals("https://$authority", platform.frontPageUrl.toString(), input)
        }
    }

    @Test
    fun `explicit schemes with ports or numeric values stay unchanged`() = runTest {
        val inputs = listOf(
            "http://localhost:8080",
            "https://example.com:8443",
            "https://user:pass@[::1]:8443/path",
            "https://[::1]/path?redirect=http://nas:0",
            "custom+app://nas:5001",
            "tel:1234",
        )
        inputs.forEach { input ->
            val result = extractor.extractInfo(DSecret.Uri(uri = input)).bind()
            val platform = assertIs<LinkInfoPlatform.Web>(result, input)

            assertEquals(input, platform.url.toString(), input)
        }
    }

    @Test
    fun `numeric communication URIs stay available to their app instead of becoming websites`() = runTest {
        val inputs = listOf("sms:1234", "SMS:1234567890", "sip:100", "facetime:12345")
        inputs.forEach { input ->
            val result = extractor.extractInfo(DSecret.Uri(uri = input)).bind()
            assertEquals(LinkInfoPlatform.Other, result, input)
        }
    }

    @Test
    fun `malformed ports and app callbacks do not acquire a localhost authority`() = runTest {
        val inputs = listOf(
            "example.com:80abc/path",
            "example.com:/path",
            "localhost:abc/path",
            "nas:+80/path",
            "nas:/path",
            "nas:abc/path",
            "myapp:/callback",
            "myapp+auth:/callback",
            "svn+ssh:22/repo",
            "tel:",
            "TEL:?x=1",
            "file:8080",
            "https:/example.com",
            "http:8080/path",
        )
        inputs.forEach { input ->
            val result = extractor.extractInfo(DSecret.Uri(uri = input)).bind()
            assertEquals(LinkInfoPlatform.Other, result, input)
        }
    }

    @Test
    fun `classifier search cases stay other`() = runTest {
        val inputs = listOf(
            "",
            "   ",
            "?q=hello",
            "hello world",
            "example",
            "/relative/path",
        )

        inputs.forEach { input ->
            val result = extractor.extractInfo(
                DSecret.Uri(uri = input),
            ).bind()

            assertEquals(LinkInfoPlatform.Other, result, input)
        }
    }

    @Test
    fun `parse failures in url-like inputs return other`() = runTest {
        val inputs = listOf(
            "[1::2::3]/path",
            "[::1/path",
            "[zz::1]:8080/path",
            "[1::2::3]:8080",
            "example..com:8080/path",
            "192.168.1.256:8080",
            "[::1]:70000",
            "[::ffff:192.168.1.1]:0/path",
            "http://example.com:70000",
            "https://example.com:0/path",
            "http://example.com:+80",
            "https://example.com:/path",
            "https://user:pass@[::1]:0/path",
            "https://[::1]:70000",
            "nas:65536",
            "example.com:70000",
            "localhost:999999/path",
            "nas:0",
            "example.com:-1/path",
            "example.com:12345678901234567890",
        )
        inputs.forEach { input ->
            val result = extractor.extractInfo(DSecret.Uri(uri = input)).bind()
            assertEquals(LinkInfoPlatform.Other, result, input)
        }
    }
}
