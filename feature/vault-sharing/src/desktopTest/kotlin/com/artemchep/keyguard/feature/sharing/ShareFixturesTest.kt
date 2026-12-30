package com.artemchep.keyguard.feature.sharing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertIs

/** Shared with browserShared. New fixtures can change while each supported version stays frozen. */
class ShareFixturesTest {
    @Test
    fun currentMessages() {
        checkProfiles(fixture("fixtures/B1"), fixture("fixtures/W1"), fixture("fixtures/control"))
    }

    @Test
    fun nativeFieldKindsRequireTheAdvertisedCapability() {
        val web = fixture("fixtures/W1")
        val native = web.getValue("native").jsonObject
        val offer = assertIs<ShareMessage.Hello>(read(native.getValue("hello")))
        assertEquals(offer, ShareProtocol.webOffer())
        val agreement = assertIs<ShareMessage.HelloAck>(read(native.getValue("agreement")))
        assertEquals(agreement, ShareProtocol.negotiate(offer, ShareProfile.Web))
        val limits = ShareProtocol.acceptWebAgreement(agreement)
        val bytes = native.getValue("manifest").toString().encodeToByteArray()
        val manifest = WebManifest.decode(bytes, limits, agreement.typedFields)
        assertEquals(listOf("login.username", null), manifest.fields.map { it.kind })
        assertEquals(native.getValue("manifest"), Json.parseToJsonElement(manifest.encode().decodeToString()))
        val legacy = assertIs<ShareMessage.HelloAck>(read(web.getValue("agreement")))
        assertFails { WebManifest.decode(bytes, ShareProtocol.acceptWebAgreement(legacy), legacy.typedFields) }
    }

    @Test
    fun frozenMessages() {
        for (version in ShareProtocol.versions) {
            val snapshot = fixture("compatibility/v$version")
            checkProfiles(
                snapshot.getValue("B1").jsonObject,
                snapshot.getValue("W1").jsonObject,
                snapshot.getValue("control").jsonObject,
            )
        }
    }

    private fun checkProfiles(
        fill: JsonObject,
        web: JsonObject,
        controls: JsonObject,
    ) {
        for ((profile, fixture) in listOf(ShareProfile.Fill to fill, ShareProfile.Web to web)) {
            val offer = assertIs<ShareMessage.Hello>(read(fixture.getValue("hello")))
            val agreed = ShareProtocol.negotiate(offer, profile)
            assertEquals(read(fixture.getValue("agreement")), agreed)
        }
        val request = assertIs<ShareMessage.Fill>(read(fill.getValue("request")))
        assertEquals(listOf("username", "password"), request.fields)
        assertEquals("https://login.example/sign-in?account=work#login", request.url)
        val response = assertIs<ShareMessage.FillResult>(read(fill.getValue("response")))
        assertEquals(request.id, response.id)
        assertEquals("synthetic", response.values.password)
        val denied = assertIs<ShareMessage.FillResult>(read(fill.getValue("unavailable")))
        assertEquals(null, denied.values.password)
        assertEquals(null, denied.values.username)
        val start = assertIs<ShareMessage.TransferStart>(read(web.getValue("start")))
        val size = web.getValue("manifest").toString().encodeToByteArray().size
        assertEquals(size, start.manifestBytes)
        assertEquals(ShareMessage.Ack(size), read(web.getValue("metadataAck")))
        assertEquals(ShareMessage.Ack(size + 3), read(web.getValue("fileAck")))
        assertEquals(
            listOf(
                ShareMessage.Verified,
                ShareMessage.Ready,
                ShareMessage.Ping,
                ShareMessage.Pong,
                ShareMessage.End,
                ShareMessage.Preparing,
                ShareMessage.Finish,
                ShareMessage.Received,
            ),
            controls.getValue("commands").jsonArray.map(::read),
        )
        assertEquals(
            ShareError.entries.map { ShareMessage.Error(it) },
            controls.getValue("errors").jsonArray.map(::read),
        )
    }

    private fun read(element: JsonElement): ShareMessage {
        val message = ShareProtocol.decode(element.toString().encodeToByteArray())
        assertEquals(element, Json.parseToJsonElement(ShareProtocol.encode(message).decodeToString()))
        return message
    }

    private fun fixture(name: String) =
        Json.parseToJsonElement(requireNotNull(javaClass.getResource("/$name.json")).readText()).jsonObject
}
