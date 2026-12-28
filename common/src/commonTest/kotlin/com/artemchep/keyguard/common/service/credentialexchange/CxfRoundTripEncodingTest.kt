package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The round-trip asymmetries that `CxfRoundTripNormalizer` deliberately refuses
 * to encode. Expressing them there would mean reimplementing the boolean
 * parsing or the address-line packing, so each is pinned here with a
 * **literal** expected value instead.
 */
class CxfRoundTripEncodingTest {
    private val harness = CxfRoundTripHarness()

    private fun roundTripField(field: DSecret.Field): DSecret.Field? = harness
        .views(cxfLoginSecret(login = DSecret.Login(password = "s3cr3t"), fields = listOf(field)))
        .actual
        .fields
        .values
        .flatten()
        .singleOrNull()

    @Test
    fun `a boolean the vault cannot store degrades to text`() {
        // The exporter does not validate the value, so "yes" reaches the wire as
        // a boolean; the importer keeps the text and drops the type instead of
        // failing the whole import.
        listOf("yes", "1", "0").forEach { value ->
            val field = roundTripField(
                DSecret.Field(name = "Flag", value = value, type = DSecret.Field.Type.Boolean),
            )
            assertEquals(DSecret.Field.Type.Text, field?.type, value)
            assertEquals(value, field?.value, value)
        }
    }

    @Test
    fun `an address line containing a newline shifts the later lines`() {
        // The lines are joined with newlines, so an embedded one is
        // indistinguishable from a separator on the way back, and three lines
        // come back as four.
        val views = harness.views(
            cxfSecret(
                type = DSecret.Type.Identity,
                identity = DSecret.Identity(address1 = "a\nb", address2 = "c", address3 = "d"),
            ),
        )
        assertEquals("a", views.actual.identity?.address1)
        assertEquals("b", views.actual.identity?.address2)
        // Everything past the second line is re-joined with a comma.
        assertEquals("c, d", views.actual.identity?.address3)
    }
}
