package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.core.store.bitwarden.ElementId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.Instant

/**
 * The id of a native account's element on the models the screens read: it travels with an
 * element and takes no part in whether two elements are equal, as the other account types
 * compare them.
 */
class DSecretElementIdTest {
    @Test
    fun `equality and hash code ignore the element id`() {
        assertIgnoresElementId(
            withId = DSecret.Field(name = "a", value = "b", type = DSecret.Field.Type.Text, elementId = ElementId("x")),
            withoutId = DSecret.Field(name = "a", value = "b", type = DSecret.Field.Type.Text),
            other = DSecret.Field(name = "a", value = "c", type = DSecret.Field.Type.Text, elementId = ElementId("x")),
        )
        assertIgnoresElementId(
            withId = DSecret.Uri(uri = "https://a.example", elementId = ElementId("x")),
            withoutId = DSecret.Uri(uri = "https://a.example"),
            other = DSecret.Uri(uri = "https://b.example", elementId = ElementId("x")),
        )
        assertIgnoresElementId(
            withId = passkey().copy(elementId = ElementId("x")),
            withoutId = passkey(),
            other = passkey().copy(counter = 2, elementId = ElementId("x")),
        )
        assertIgnoresElementId(
            withId = DSecret.Login.PasswordHistory("a", lastUsedDate = null, elementId = ElementId("x")),
            withoutId = DSecret.Login.PasswordHistory("a", lastUsedDate = null),
            other = DSecret.Login.PasswordHistory("b", lastUsedDate = null, elementId = ElementId("x")),
        )
    }

    @Test
    fun `copy keeps the element id`() {
        val field = DSecret.Field(name = "a", type = DSecret.Field.Type.Text, elementId = ElementId("x"))
        assertEquals("x", field.copy(value = "b").elementId.value)
        assertEquals("x", DSecret.Uri(uri = "a", elementId = ElementId("x")).copy(uri = "b").elementId.value)
    }

    private fun <T> assertIgnoresElementId(
        withId: T,
        withoutId: T,
        other: T,
    ) {
        assertEquals(withoutId, withId)
        assertEquals(withoutId.hashCode(), withId.hashCode())
        assertNotEquals(other, withId)
    }

    private fun passkey() = DSecret.Login.Fido2Credentials(
        credentialId = "credential",
        keyType = "public-key",
        keyAlgorithm = "ECDSA",
        keyCurve = "P-256",
        keyValue = "value",
        rpId = "example.com",
        rpName = null,
        counter = 1,
        userHandle = null,
        userName = null,
        userDisplayName = null,
        discoverable = true,
        creationDate = Instant.parse("2026-01-01T00:00:00Z"),
    )
}
