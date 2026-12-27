package com.artemchep.keyguard.common.service.credentialexchange

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import com.artemchep.keyguard.util.webauthn.crypto.PasskeyKeyProfile
import kotlin.io.encoding.Base64
import kotlin.test.Test

/**
 * Whatever the Keyguard exporter emits, the Keyguard importer reconstructs.
 *
 * Each case projects the source item and the requests it round-tripped into
 * onto one [CxfRoundTripView] and compares them whole, so a member nobody
 * thought to assert cannot quietly disappear: it either survives, or it is
 * absent from the view by an explicit, documented erasure in
 * `CxfRoundTripNormalizer`.
 */
class CxfRoundTripViewTest {
    private val harness = CxfRoundTripHarness()

    @Test
    fun `a login with a passkey and a totp round-trips`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(
                    username = "alice@example.com",
                    password = "s3cr3t",
                    fido2Credentials = listOf(cxfFido2Credential()),
                    totp = cxfTotpAuth(),
                ),
            ),
        )
    }

    @Test
    fun `all supported passkey profiles round trip through credential exchange`() {
        PasskeyKeyProfile.entries.forEach(::checkPasskeyRoundTrip)
    }

    private fun checkPasskeyRoundTrip(profile: PasskeyKeyProfile) {
        val material = NativePasskeyCrypto.generate(profile.signatureAlgorithm)
        val key = try {
            Base64.Default.encode(material.privateKeyPkcs8)
        } finally {
            material.clear()
        }
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(
                    fido2Credentials = listOf(
                        cxfFido2Credential(
                            keyAlgorithm = profile.keyAlgorithm,
                            keyCurve = profile.keyCurve,
                            keyValue = key,
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `a login with several passkeys keeps all of them`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(
                    password = "s3cr3t",
                    fido2Credentials = listOf(
                        cxfFido2Credential(credentialId = "AAECAwQFBg"),
                        cxfFido2Credential(credentialId = "BgUEAwIBAA", rpId = "other.example"),
                        // A second one of the same site is not a duplicate.
                        cxfFido2Credential(credentialId = "AQECAwQFBg"),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `a login with uris and an android app round-trips`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(password = "s3cr3t"),
                uris = listOf(
                    // The scope splits urls from android apps, so the original
                    // interleaving is not recoverable.
                    DSecret.Uri(uri = "androidapp://com.example.first"),
                    DSecret.Uri(uri = "https://example.com"),
                    DSecret.Uri(uri = "example.org"),
                    DSecret.Uri(
                        uri = "androidapp://com.example.app",
                        signatures = listOf(
                            DSecret.Uri.Signature(certFingerprintSha256 = cxfCertFingerprint()),
                        ),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `uris the scope cannot carry are dropped`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(password = "s3cr3t"),
                uris = listOf(
                    DSecret.Uri(uri = "   "),
                    DSecret.Uri(uri = "cmd://echo hi"),
                    DSecret.Uri(
                        uri = "https://regex.example",
                        match = DSecret.Uri.MatchType.RegularExpression,
                    ),
                    DSecret.Uri(uri = "androidapp://"),
                    DSecret.Uri(uri = "https://example.com"),
                ),
            ),
        )
    }

    @Test
    fun `a card round-trips`() {
        harness.assertRoundTrips(
            cxfSecret(
                type = DSecret.Type.Card,
                card = DSecret.Card(
                    cardholderName = "Alice Example",
                    brand = "Visa",
                    number = "4111111111111111",
                    code = "123",
                    expMonth = "5",
                    expYear = "2027",
                    fromMonth = "1",
                    fromYear = "2024",
                ),
            ),
        )
    }

    @Test
    fun `an identity round-trips through the split and re-merge`() {
        harness.assertRoundTrips(
            cxfSecret(
                type = DSecret.Type.Identity,
                identity = DSecret.Identity(
                    title = "Dr",
                    firstName = "Alice",
                    middleName = "Betty",
                    lastName = "Example",
                    address1 = "1 Main St",
                    address2 = "Apt 2",
                    city = "Springfield",
                    state = "OR",
                    postalCode = "97477",
                    country = "US",
                    phone = "555-0100",
                    company = "Acme",
                    email = "alice@example.com",
                    username = "acme",
                    ssn = "078-05-1120",
                    passportNumber = "P123456",
                    licenseNumber = "DL123456",
                ),
            ),
        )
    }

    @Test
    fun `an identity with a gap in its address lines closes up`() {
        // The lines are joined with newlines and re-split positionally, so an
        // address2-only identity comes back as address1.
        harness.assertRoundTrips(
            cxfSecret(
                type = DSecret.Type.Identity,
                identity = DSecret.Identity(address2 = "Apt 2", city = "Springfield"),
            ),
        )
    }

    @Test
    fun `a secure note round-trips`() {
        harness.assertRoundTrips(
            cxfSecret(type = DSecret.Type.SecureNote, notes = "remember this"),
        )
    }

    @Test
    fun `custom fields round-trip`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(password = "s3cr3t"),
                fields = listOf(
                    DSecret.Field(name = "Text", value = "v", type = DSecret.Field.Type.Text),
                    DSecret.Field(name = "Hidden", value = "h", type = DSecret.Field.Type.Hidden),
                    DSecret.Field(name = "Boolean", value = "true", type = DSecret.Field.Type.Boolean),
                ),
            ),
        )
    }

    @Test
    fun `fields the format cannot carry are dropped`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(password = "s3cr3t"),
                fields = listOf(
                    DSecret.Field(name = "Kept", value = "v", type = DSecret.Field.Type.Text),
                    DSecret.Field(name = "Blank", value = "  ", type = DSecret.Field.Type.Text),
                    DSecret.Field(name = "NoValue", value = null, type = DSecret.Field.Type.Text),
                    DSecret.Field(
                        name = "Linked",
                        value = "v",
                        linkedId = DSecret.Field.LinkedId.Login_Username,
                        type = DSecret.Field.Type.Linked,
                    ),
                    DSecret.Field(name = "  ", value = "unnamed", type = DSecret.Field.Type.Text),
                ),
            ),
        )
    }

    @Test
    fun `an item carrying every payload comes back as several requests`() {
        // One vault item, four create requests — the exporter reads every
        // sub-object regardless of `secret.type`, and the importer rebuilds one
        // request per payload.
        harness.assertRoundTrips(
            cxfSecret(
                type = DSecret.Type.Login,
                login = DSecret.Login(username = "alice", password = "s3cr3t"),
                card = DSecret.Card(number = "4111", expMonth = "5", expYear = "2027"),
                identity = DSecret.Identity(firstName = "Alice", city = "Springfield"),
                sshKey = DSecret.SshKey(
                    privateKey = "pem",
                    publicKey = "ssh-ed25519 AAAA",
                ),
                notes = "a note on every request",
            ),
        )
    }

    @Test
    fun `a blank title comes back absent`() {
        // The commit step later substitutes a translated placeholder; at plan
        // level the title is simply gone.
        harness.assertRoundTrips(
            cxfLoginSecret(name = "   ", login = DSecret.Login(password = "s3cr3t")),
        )
    }

    @Test
    fun `unsupported passkey key metadata is excluded and counted`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(
                    password = "s3cr3t",
                    // One credential per member, so each is refused on its own.
                    fido2Credentials = listOf(
                        cxfFido2Credential(keyType = "not-public-key"),
                        cxfFido2Credential(keyAlgorithm = "RSA"),
                        cxfFido2Credential(keyCurve = "P-521"),
                    ),
                ),
            ),
            expectedExportSkips = cxfExportSkips(CxfExportSkipReason.Passkey to 3),
        )
    }

    @Test
    fun `a steam token round-trips as the steam extension`() {
        harness.assertRoundTrips(
            cxfLoginSecret(
                login = DSecret.Login(password = "s3cr3t", totp = cxfSteamTotp()),
            ),
        )
    }
}
