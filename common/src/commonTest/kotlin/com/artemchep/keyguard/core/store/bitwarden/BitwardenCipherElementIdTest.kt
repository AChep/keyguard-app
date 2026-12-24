package com.artemchep.keyguard.core.store.bitwarden

import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class BitwardenCipherElementIdTest {
    private val json = createApplicationJson()

    @Test
    fun `equality and hash code ignore the element id`() {
        assertIgnoresElementId(
            withId = field(ElementId("a")),
            withoutId = field(ElementId.Empty),
            other = field(ElementId("a")).copy(name = "other"),
        )
        assertIgnoresElementId(
            withId = uri(ElementId("a")),
            withoutId = uri(ElementId.Empty),
            other = uri(ElementId("a")).copy(uri = "https://other.example.com"),
        )
        assertIgnoresElementId(
            withId = passkey(ElementId("a")),
            withoutId = passkey(ElementId.Empty),
            other = passkey(ElementId("a")).copy(counter = "2"),
        )
        assertIgnoresElementId(
            withId = passwordHistory(ElementId("a")),
            withoutId = passwordHistory(ElementId.Empty),
            other = passwordHistory(ElementId("a")).copy(password = "other"),
        )
    }

    @Test
    fun `copy keeps the element id`() {
        assertEquals("a", field(ElementId("a")).copy(name = "other").elementId.value)
        assertEquals("a", uri(ElementId("a")).copy(uri = "https://other.example.com").elementId.value)
        assertEquals("a", passkey(ElementId("a")).copy(counter = "2").elementId.value)
        assertEquals("a", passwordHistory(ElementId("a")).copy(password = "other").elementId.value)
    }

    @Test
    fun `password history keeps its own computed id`() {
        val entry = passwordHistory(ElementId("a"))
        assertEquals(passwordHistory(ElementId.Empty).id, entry.id)
        assertNotEquals("a", entry.id)
    }

    @Test
    fun `an element without an id is written as before`() {
        assertEquals(
            json.encodeToString(
                OldField.serializer(),
                OldField(name = "name", value = "value", type = BitwardenCipher.Field.Type.Text),
            ),
            json.encodeToString(BitwardenCipher.Field.serializer(), field(ElementId.Empty)),
        )
        assertEquals(
            json.encodeToString(
                OldUri.serializer(),
                OldUri(uri = URI, match = BitwardenCipher.Login.Uri.MatchType.Host),
            ),
            json.encodeToString(BitwardenCipher.Login.Uri.serializer(), uri(ElementId.Empty)),
        )
        assertEquals(
            json.encodeToString(OldFido2Credentials.serializer(), oldPasskey()),
            json.encodeToString(BitwardenCipher.Login.Fido2Credentials.serializer(), passkey(ElementId.Empty)),
        )
        assertEquals(
            json.encodeToString(
                OldPasswordHistory.serializer(),
                OldPasswordHistory(password = "password", lastUsedDate = DATE),
            ),
            json.encodeToString(BitwardenCipher.Login.PasswordHistory.serializer(), passwordHistory(ElementId.Empty)),
        )
    }

    @Test
    fun `an old element reads with an empty id`() {
        val field = json.decodeFromString(
            BitwardenCipher.Field.serializer(),
            """{"name":"name","value":"value","type":"Text"}""",
        )
        assertTrue(field.elementId.isEmpty())
        assertEquals("name", field.name)

        val uri = json.decodeFromString(
            BitwardenCipher.Login.Uri.serializer(),
            """{"uri":"$URI","match":"Host"}""",
        )
        assertTrue(uri.elementId.isEmpty())
        assertEquals(URI, uri.uri)

        val history = json.decodeFromString(
            BitwardenCipher.Login.PasswordHistory.serializer(),
            """{"password":"password"}""",
        )
        assertTrue(history.elementId.isEmpty())
        assertEquals("password", history.password)

        val passkey = json.decodeFromString(
            BitwardenCipher.Login.Fido2Credentials.serializer(),
            json.encodeToString(OldFido2Credentials.serializer(), oldPasskey()),
        )
        assertTrue(passkey.elementId.isEmpty())
        assertEquals("1", passkey.counter)
    }

    @Test
    fun `an element with an id round trips`() {
        assertRoundTrips(BitwardenCipher.Field.serializer(), field(ElementId("field-id")))
        assertRoundTrips(BitwardenCipher.Login.Uri.serializer(), uri(ElementId("uri-id")))
        assertRoundTrips(BitwardenCipher.Login.Fido2Credentials.serializer(), passkey(ElementId("passkey-id")))
        assertRoundTrips(BitwardenCipher.Login.PasswordHistory.serializer(), passwordHistory(ElementId("history-id")))
    }

    @Test
    fun `a cipher keeps the ids of its elements`() {
        val cipher = BitwardenCipher(
            accountId = "account",
            cipherId = "cipher",
            revisionDate = DATE,
            service = BitwardenService(),
            name = "name",
            notes = null,
            favorite = false,
            fields = listOf(field(ElementId("field-id")), field(ElementId.Empty)),
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.Login,
            login = BitwardenCipher.Login(
                uris = listOf(uri(ElementId("uri-id"))),
                fido2Credentials = listOf(passkey(ElementId("passkey-id"))),
            ),
            passwordHistory = listOf(passwordHistory(ElementId("history-id"))),
        )
        val decoded = json.decodeFromString(
            BitwardenCipher.serializer(),
            json.encodeToString(BitwardenCipher.serializer(), cipher),
        )
        assertEquals(listOf("field-id", ""), decoded.fields.map { it.elementId.value })
        assertEquals("uri-id", decoded.login?.uris?.single()?.elementId?.value)
        assertEquals("passkey-id", decoded.login?.fido2Credentials?.single()?.elementId?.value)
        assertEquals("history-id", decoded.passwordHistory.single().elementId.value)
    }

    private fun <T> assertIgnoresElementId(
        withId: T,
        withoutId: T,
        other: T,
    ) {
        assertEquals(withoutId, withId)
        assertEquals(withoutId.hashCode(), withId.hashCode())
        assertFalse(withId == other)
    }

    private fun <T> assertRoundTrips(
        serializer: KSerializer<T>,
        value: T,
    ) {
        val encoded = json.encodeToString(serializer, value)
        assertTrue("\"elementId\"" in encoded, encoded)
        val decoded = json.decodeFromString(serializer, encoded)
        assertEquals(value, decoded)
        assertEquals(
            json.encodeToString(serializer, value),
            json.encodeToString(serializer, decoded),
        )
    }

    private fun field(elementId: ElementId) = BitwardenCipher.Field(
        name = "name",
        value = "value",
        type = BitwardenCipher.Field.Type.Text,
        elementId = elementId,
    )

    private fun uri(elementId: ElementId) = BitwardenCipher.Login.Uri(
        uri = URI,
        match = BitwardenCipher.Login.Uri.MatchType.Host,
        elementId = elementId,
    )

    private fun passkey(elementId: ElementId) = BitwardenCipher.Login.Fido2Credentials(
        credentialId = "credential",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "key",
        rpId = "example.com",
        rpName = "Example",
        counter = "1",
        discoverable = "true",
        creationDate = DATE,
        elementId = elementId,
    )

    private fun passwordHistory(elementId: ElementId) = BitwardenCipher.Login.PasswordHistory(
        password = "password",
        lastUsedDate = DATE,
        elementId = elementId,
    )

    // The stored form before the element id, as it was.

    @Serializable
    private data class OldField(
        val name: String? = null,
        val value: String? = null,
        val linkedId: BitwardenCipher.Field.LinkedId? = null,
        val type: BitwardenCipher.Field.Type,
    )

    @Serializable
    private data class OldUri(
        val uri: String? = null,
        val uriChecksumBase64: String? = null,
        val match: BitwardenCipher.Login.Uri.MatchType? = null,
        val signatures: List<BitwardenCipher.Login.Uri.Signature> = emptyList(),
    )

    @Serializable
    private data class OldFido2Credentials(
        val credentialId: String? = null,
        val keyType: String,
        val keyAlgorithm: String,
        val keyCurve: String,
        val keyValue: String,
        val rpId: String,
        val rpName: String?,
        val counter: String,
        val userHandle: String? = null,
        val userName: String? = null,
        val userDisplayName: String? = null,
        val discoverable: String,
        val creationDate: Instant,
        val prfSecret: String? = null,
        val prfSecretWithoutUv: String? = null,
    )

    private fun oldPasskey() = OldFido2Credentials(
        credentialId = "credential",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "key",
        rpId = "example.com",
        rpName = "Example",
        counter = "1",
        discoverable = "true",
        creationDate = DATE,
    )

    @Serializable
    private data class OldPasswordHistory(
        val password: String,
        val lastUsedDate: Instant? = null,
    ) {
        val id = kotlin.run {
            val timestamp = lastUsedDate
                ?.takeUnless { it.epochSeconds == 0L }
            "$password|timestamp=$timestamp"
        }
    }

    private companion object {
        const val URI = "https://example.com"
        val DATE = Instant.parse("2026-01-02T03:04:05Z")
    }
}
