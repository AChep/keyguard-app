package com.artemchep.keyguard.feature.sharing

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

class ShareProtocolTest {
    private val hello = ShareMessage.Hello("B1", 1, 1, emptyList())

    @Test
    fun highestCommonVersionAndOnlyMutualCapabilities() {
        val newer = hello.copy(version = 3, capabilities = listOf("unknown", "future"))
        val agreed = ShareProtocol.negotiate(newer, ShareProfile.Fill, setOf("other", "future"), 1..2)
        assertEquals(2, agreed.version)
        assertEquals(listOf("future"), agreed.capabilities)
        assertEquals(1, ShareProtocol.negotiate(hello, ShareProfile.Fill, localVersions = 1..3).version)
        assertEquals(emptyList(), ShareProtocol.negotiate(newer, ShareProfile.Fill).capabilities)
        for ((offer, versions) in listOf(hello to 2..3, newer.copy(min = 2) to 1..1)) {
            val failure = assertFailsWith<ShareViolation> {
                ShareProtocol.negotiate(offer, ShareProfile.Fill, localVersions = versions)
            }
            assertEquals(ShareError.UNSUPPORTED_VERSION, failure.reason)
        }
    }

    @Test
    fun profilesAndMandatoryFieldsNeverChange() {
        val limits = WebLimits.local
        for (offer in listOf(
            hello.copy(profile = "W1"),
            hello.copy(min = 0),
            hello.copy(min = 2),
            hello.copy(limits = limits),
            hello.copy(capabilities = listOf("a", "a")),
            hello.copy(capabilities = listOf("bad name")),
            hello.copy(capabilities = List(33) { "cap$it" }),
        )) {
            assertFails { ShareProtocol.negotiate(offer, ShareProfile.Fill) }
        }
        assertFails { ShareProtocol.negotiate(hello.copy(profile = "W1"), ShareProfile.Web) }
        val offered = limits.copy(fields = 2, files = 8, fileBytes = 12, manifestBytes = Int.MAX_VALUE)
        val web = hello.copy(profile = "W1", limits = offered)
        assertEquals(limits.copy(fields = 2, fileBytes = 12), ShareProtocol.negotiate(web, ShareProfile.Web).limits)
        assertFails { offered.copy(files = -1) }
    }

    @Test
    fun fillRequiresACompleteHttpsPageAndOnlyTheRequestedFields() {
        fun request(url: String) = ShareMessage.Fill(1, url, listOf("password"))
        for (url in listOf(
            "http://example.com/", "https://example.com", "https://example.com?query/path",
            "https://user@example.com/", "https://example.com./", "https://example.com/\n",
            "https://example.com/\\", "https://example.com/\"", "https://example.com/a b",
            "https://" + "a".repeat(260) + "/",
        )) {
            assertFails { request(url) }
        }
        val url = "https://example.com:8443/".padEnd(8192, 'x')
        assertFails { request(url + "x") }
        val fill = request(url)
        assertEquals(false, fill.username)
        assertEquals(true, fill.password)
    }

    @Test
    fun optionalMetadataIsIgnoredButUnknownRequestsAreRejected() {
        fun decode(text: String) = ShareProtocol.decode(text.encodeToByteArray())
        assertEquals(ShareMessage.Verified, decode("""{"type":"verified","meta":{"future":true}}"""))
        for (invalid in listOf(
            """{"type":"verified","permission":true}""",
            """{"type":"ready","meta":"x"}""",
            """{"type":"ack","bytes":"10"}""",
            """{"type":"fill","id":1,"fields":["password"]}""",
            """{"type":"fill","id":1,"origin":"https://example.com","fields":["password"]}""",
            """{"type":"fill","id":1,"url":"https://a.co/","origin":"https://b.co","fields":["password"]}""",
            """{"type":"fill","id":1,"url":"https://example.com/","fields":["password","password"]}""",
            """{"type":"fill","id":1,"url":"https://example.com/","fields":[]}""",
            """{"type":"fill","id":1,"url":"https://example.com/","fields":["password"],"otp":true}""",
            "verified",
        )) {
            assertFails { decode(invalid) }
        }
        val otp = """{"type":"fill","id":1,"url":"https://example.com/","fields":["otp"]}"""
        for (command in listOf(otp, """{"type":"browse"}""")) {
            assertEquals(
                ShareError.UNSUPPORTED_OPERATION,
                assertFailsWith<ShareViolation> { decode(command) }.reason,
            )
        }
    }

    @Test
    fun qrExtensionsAreBoundToTheHandshakeAndUnknownCriticalTypesFail() {
        val expiry = 1_900_000_000_000L
        val key = Base64.encode(ByteArray(32) { 1 })
        val base = "KGS1:B1:$expiry:$key:$key"
        fun parse(bytes: ByteArray) = ShareInvite.parse("$base:${Base64.encode(bytes)}", expiry - 1)
        val invite = parse(byteArrayOf(1, 0, 1, 42))
        assertEquals(
            "keyguard-share/browser-fill/v1/4/phone-initiator/$expiry/test:AQABKg==",
            invite.prologue("test").decodeToString(),
        )
        for (bad in listOf(
            byteArrayOf(1, 0),
            byteArrayOf(-127, 0, 0),
            byteArrayOf(1, 0, 1),
            byteArrayOf(1, 0, 0, 1, 0, 0),
            byteArrayOf(2, 0, 0, 1, 0, 0),
            ByteArray(257),
        )) {
            assertFails { parse(bad) }
        }
    }
}
