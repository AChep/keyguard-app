package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2Extensions
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2HmacCredentials
import com.artemchep.keyguard.common.service.imports.impl.pass.ParsedPassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.PassPasskey
import com.artemchep.keyguard.common.service.imports.impl.pass.parsePassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.parsePassPasskeyFileOrNull
import com.artemchep.keyguard.common.service.imports.impl.pass.withFallbackValues
import com.artemchep.keyguard.util.webauthn.PasskeyBase64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val SECRET = "MFRGGZDFMZTWQ2LK"
private const val OTP_URI = "otpauth://totp/Example:alice?secret=$SECRET&issuer=Example"

/**
 * The passkeys Android Password Store keeps in line 1 and Passless keeps as
 * a whole entry, both in CBOR, built here with a writer of the tests' own.
 * Whether Keyguard can sign with a key is up to the import, see
 * `PassImporterCborPasskeyTest`.
 */
class PassEntryCborPasskeyTest {
    private val apsPath = listOf("example.com", CBOR_CREDENTIAL_ID_HEX)
    private val passlessPath = listOf("fido2", "example.com", CBOR_CREDENTIAL_ID_HEX)

    private val apsPasskey = PassPasskey(
        rpId = "example.com",
        rpName = "Example",
        credentialId = CBOR_CREDENTIAL_ID.toBase64Url(),
        userHandle = CBOR_USER_HANDLE.toBase64Url(),
        userName = "alice",
        userDisplayName = "Alice",
        key = p256Pkcs8WithoutPublicKey().toBase64Url(),
        counter = 0,
        creationDate = Instant.fromEpochSeconds(CBOR_CREATED),
    )

    @Test
    fun `an android password store passkey in line 1 is read into a passkey`() {
        val entry = parse(apsPath, "${apsPasskeyLine()}\n")

        assertEquals(apsPasskey, entry.passkeys.single())
        assertEquals(0, entry.invalidPasskeyCount)
        assertNull(entry.password)
        assertNull(entry.notes)
        assertTrue(entry.isPasskeyFile)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
        // Named by the hex of its id, the entry takes the account's name.
        assertEquals("alice", entry.title)
        assertEquals(listOf("example.com"), entry.folders)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
    }

    @Test
    fun `byte arrays read as byte strings too`() {
        val line = apsPasskeyLine(
            "id" to CBOR_CREDENTIAL_ID,
            "user" to mapOf("id" to CBOR_USER_HANDLE, "name" to "alice", "display_name" to "Alice"),
            "private_key" to PASSKEY_P256_D,
        )

        assertEquals(apsPasskey, parse(apsPath, line).passkeys.single())
    }

    @Test
    fun `line 1 reads with or without padding`() {
        // With this zone the encoding has both padding and a character
        // of the base64url alphabet only.
        val padded = PasskeyBase64.encodeToStringPadding(cborOf(apsPasskeyMap("zone" to "~~~")))
        assertTrue(padded.endsWith("="))
        val unpadded = parse(apsPath, padded.trimEnd('=')).passkeys.single()
        assertEquals(apsPasskey.rpId, unpadded.rpId)

        assertEquals(unpadded, parse(apsPath, padded).passkeys.single())
        // In the standard alphabet it is not base64url.
        val standard = padded.replace('-', '+').replace('_', '/')
        assertNotEquals(padded, standard)
        assertEquals(standard, parse(apsPath, standard).password)
    }

    @Test
    fun `the other lines of an android password store entry fill in the login`() {
        val text = listOf(
            apsPasskeyLine(),
            OTP_URI,
            "url: https://login.example.com",
            "pin: 1234",
            "",
            "Recovery codes are in the safe.",
        ).joinToString("\n")

        val entry = parse(apsPath, text)
        assertNull(entry.password)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://login.example.com"), entry.uris)
        assertEquals(OTP_URI, entry.totp)
        assertEquals("pin: 1234\n\nRecovery codes are in the safe.", entry.notes)
        assertEquals(1, entry.passkeys.size)
        assertFalse(PASSKEY_P256_D.toBase64Url() in "$entry", "$entry")
    }

    @Test
    fun `an ed25519 or rsa passkey is counted`() {
        val keys = mapOf(
            -8 to ByteArray(32) { 1 },
            -257 to ByteArray(512) { 2 },
        )
        keys.forEach { (alg, key) ->
            val line = apsPasskeyLine("alg" to alg, "private_key" to key.cborUints())
            val entry = parse(apsPath, line)
            assertEquals(emptyList(), entry.passkeys, "$alg")
            assertEquals(1, entry.invalidPasskeyCount, "$alg")
            assertNull(entry.password, "$alg")
            assertEquals(ParsedPassEntry.Kind.UnusablePasskeys, entry.kind, "$alg")

            // With a one-time password, it is a login of that.
            val login = parse(apsPath, "$line\n$OTP_URI")
            assertEquals(ParsedPassEntry.Kind.Login, login.kind, "$alg")
            assertEquals("alice", login.title, "$alg")
            assertNull(login.username, "$alg")
        }
    }

    @Test
    fun `members missing or of another type make the passkey unusable`() {
        val cases = mapOf(
            "No relying party id" to apsPasskeyLine("rp" to mapOf("name" to "Example")),
            "Relying party not a map" to apsPasskeyLine("rp" to "example.com"),
            "No user handle" to apsPasskeyLine("user" to mapOf("name" to "alice")),
            "Id not bytes" to apsPasskeyLine("id" to "abc"),
            "Byte value too large" to apsPasskeyLine("id" to listOf(1, 256)),
            "Negative byte value" to apsPasskeyLine("id" to listOf(1, -1)),
            "Key of 33 bytes" to apsPasskeyLine("private_key" to (byteArrayOf(0) + PASSKEY_P256_D).cborUints()),
            "Empty key" to apsPasskeyLine("private_key" to emptyList<Int>()),
            "Algorithm as text" to apsPasskeyLine("alg" to "ES256"),
            "Negative counter" to apsPasskeyLine("sign_count" to -1),
            "Counter beyond 64 bits" to apsPasskeyLine("sign_count" to CborRaw(uint64Max())),
        )

        cases.forEach { (case, line) ->
            val entry = parse(apsPath, line)
            assertEquals(emptyList(), entry.passkeys, case)
            assertEquals(1, entry.invalidPasskeyCount, case)
            assertNull(entry.password, case)
        }
    }

    @Test
    fun `optional members may be missing or null`() {
        val line = apsPasskeyLine(
            "rp" to mapOf("id" to "example.com", "name" to null),
            "user" to mapOf("id" to emptyList<Int>(), "name" to "alice", "display_name" to null),
            "sign_count" to CborAbsent,
            "created" to CborAbsent,
            "zone" to CborAbsent,
        )

        val passkey = parse(apsPath, line).passkeys.single()
        assertNull(passkey.rpName)
        assertNull(passkey.userHandle)
        assertNull(passkey.userDisplayName)
        assertEquals(0, passkey.counter)
        assertNull(passkey.creationDate)
    }

    @Test
    fun `a large counter is capped and a creation date out of range is unknown`() {
        val line = apsPasskeyLine(
            "sign_count" to (1L shl 40),
            "created" to CborRaw(uint64Max()),
        )

        val passkey = parse(apsPath, line).passkeys.single()
        assertEquals(Int.MAX_VALUE, passkey.counter)
        assertNull(passkey.creationDate)
    }

    @Test
    fun `a short scalar is left padded`() {
        val d = PASSKEY_P256_D.copyOfRange(1, 32)
        val passkey = parse(apsPath, apsPasskeyLine("private_key" to d.cborUints())).passkeys.single()

        assertEquals(p256Pkcs8WithoutPublicKey(byteArrayOf(0) + d).toBase64Url(), passkey.key)
    }

    @Test
    fun `a long base64url password under a passkey name is a password`() {
        val token = "pQECAyYgASFYIA-_".repeat(8)

        val entry = parse(apsPath, "$token\nuser: bob")
        assertEquals(token, entry.password)
        assertEquals(CBOR_CREDENTIAL_ID_HEX, entry.title)
        assertFalse(entry.isPasskeyFile)
        assertEquals(0, entry.invalidPasskeyCount)
        assertEquals("bob", entry.username)
    }

    @Test
    fun `a file the user renamed keeps its name`() {
        val renamed = parse(listOf("example.com", "Work account"), apsPasskeyLine())
        assertEquals("Work account", renamed.title)
        assertEquals("alice", renamed.username)

        // The hex may be in upper case.
        assertEquals("alice", parse(listOf(CBOR_CREDENTIAL_ID_HEX.uppercase()), apsPasskeyLine()).title)
    }

    @Test
    fun `the title falls back to the display name and then the relying party`() {
        val noName = apsPasskeyLine(
            "user" to mapOf("id" to CBOR_USER_HANDLE.cborUints(), "name" to " ", "display_name" to "Alice"),
        )
        assertEquals("Alice", parse(apsPath, noName).title)

        val noNames = apsPasskeyLine("user" to mapOf("id" to CBOR_USER_HANDLE.cborUints(), "name" to null))
        assertEquals("example.com", parse(apsPath, noNames).title)
    }

    @Test
    fun `the file name never becomes the username`() {
        val noNames = cborOf(
            passlessPasskeyMap("user" to mapOf("id" to CBOR_USER_HANDLE.cborUints(), "name" to null)),
        )
        val unnamed = passless(listOf("fido2", "example.com", "bob"), noNames)
        assertEquals("bob", unnamed.title)
        assertNull(unnamed.username)

        // Nor does it when the passkey does not import.
        val ed25519 = apsPasskeyLine("alg" to -8)
        val login = parse(listOf("example.com", "bob"), "$ed25519\n$OTP_URI")
        assertEquals(ParsedPassEntry.Kind.Login, login.kind)
        assertNull(login.username)
        assertEquals(listOf("https://example.com"), login.uris)
    }

    @Test
    fun `cbor that does not read is a password`() {
        val passkey = cborOf(apsPasskeyMap())
        val members = apsPasskeyMap()
        val indefiniteMap = mutableListOf<Byte>(0xbf.toByte()).apply {
            members.forEach { (name, value) -> addAll(cborOf(name).toList() + cborOf(value).toList()) }
            add(0xff.toByte())
        }.toByteArray()
        val indefiniteId = cborOf(
            apsPasskeyMap(
                "id" to CborRaw(byteArrayOf(0x9f.toByte()) + cborOf(1) + cborOf(2) + byteArrayOf(0xff.toByte())),
            ),
        )
        val cases = mapOf(
            "Truncated" to passkey.copyOf(passkey.size - 1),
            "Trailing byte" to passkey + 0,
            "Indefinite map" to indefiniteMap,
            "Indefinite array" to indefiniteId,
            "Nested too deep" to cborOf(apsPasskeyMap("x" to nested(40))),
            "Nested very deep" to cborOf(apsPasskeyMap("x" to CborRaw(ByteArray(10_000) { 0x81.toByte() } + 0))),
            "Not utf-8" to cborOf(apsPasskeyMap("zone" to CborRaw(byteArrayOf(0x62, 0xc3.toByte(), 0x28)))),
            "Length past the end" to cborOf(apsPasskeyMap("zone" to CborRaw(byteArrayOf(0x7a, 0x7f, 0, 0, 0)))),
            "Indefinite byte string" to cborOf(
                apsPasskeyMap("x" to CborRaw(byteArrayOf(0x5f, 0x41, 0x00, 0xff.toByte()))),
            ),
            "Too large" to cborOf(apsPasskeyMap("x" to ByteArray(16_384))),
            "Array" to cborOf(listOf(apsPasskeyMap())),
            "Map without a key" to cborOf(apsPasskeyMap("private_key" to CborAbsent)),
        )

        cases.forEach { (case, bytes) ->
            val line = bytes.toBase64Url()
            val entry = parse(apsPath, line)
            assertEquals(line, entry.password, case)
            assertEquals(emptyList(), entry.passkeys, case)
            assertEquals(0, entry.invalidPasskeyCount, case)
            assertFalse(entry.isPasskeyFile, case)
            assertNull(parsePassPasskeyFileOrNull(passlessPath, bytes), case)
        }
    }

    @Test
    fun `a passless passkey file is read with its counter and flags`() {
        val entry = passless(passlessPath, cborOf(passlessPasskeyMap("discoverable" to false)))

        assertEquals(
            apsPasskey.copy(
                rpName = null,
                counter = 42,
                discoverable = false,
                fido2Extensions = CxfFido2Extensions(
                    hmacCredentials = CxfFido2HmacCredentials(
                        algorithm = "hmac-sha256",
                        credWithUv = CBOR_CRED_RANDOM.toBase64Url(),
                    ),
                ),
            ),
            entry.passkeys.single(),
        )
        assertEquals("alice", entry.title)
        assertEquals(listOf("fido2", "example.com"), entry.folders)
        assertTrue(entry.isPasskeyFile)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
        assertNull(entry.notes)
    }

    @Test
    fun `passless members a writer may leave out or set to null`() {
        val bytes = cborOf(
            passlessPasskeyMap(
                "key_provider" to CborAbsent,
                "key_format_version" to 1,
                "discoverable" to CborAbsent,
                "backup_state" to true,
                "public_key" to null,
                "extensions" to mapOf("cred_protect" to null, "hmac_secret" to null, "cred_random" to null),
            ),
        )

        val passkey = passless(passlessPath, bytes).passkeys.single()
        assertNull(passkey.discoverable)
        assertNull(passkey.fido2Extensions)
    }

    @Test
    fun `a passless key held by a provider or of another format is counted`() {
        val cases = mapOf(
            "TPM" to passlessPasskeyMap("key_provider" to "tpm-v1".encodeToByteArray().cborUints()),
            "Software provider named" to passlessPasskeyMap(
                "key_provider" to "software-v1".encodeToByteArray().cborUints(),
                "key_format_version" to 1,
            ),
            "Format 2" to passlessPasskeyMap("key_format_version" to 2),
            "Format as text" to passlessPasskeyMap("key_format_version" to "1"),
            "Seed not bytes" to passlessPasskeyMap("extensions" to mapOf("cred_random" to "seed")),
        )

        cases.forEach { (case, map) ->
            val entry = passless(passlessPath, cborOf(map))
            assertEquals(emptyList(), entry.passkeys, case)
            assertEquals(1, entry.invalidPasskeyCount, case)
            assertEquals(ParsedPassEntry.Kind.UnusablePasskeys, entry.kind, case)
        }
    }

    @Test
    fun `an entry that is not a cbor passkey is not a passkey file`() {
        val cases = mapOf(
            "Text" to "hunter2\nuser: alice".encodeToByteArray(),
            "Binary" to byteArrayOf(0x00, 0x01, 0x02),
            "Empty" to ByteArray(0),
            "Other map" to cborOf(mapOf("id" to 1, "rp" to 2)),
            "Base64 line" to apsPasskeyLine().encodeToByteArray(),
        )

        cases.forEach { (case, bytes) ->
            assertNull(parsePassPasskeyFileOrNull(passlessPath, bytes), case)
        }
    }

    private fun parse(
        path: List<String>,
        text: String,
    ): ParsedPassEntry = assertNotNull(parsePassEntry(path, text))
        .withFallbackValues(::isTestDomain)

    private fun passless(
        path: List<String>,
        bytes: ByteArray,
    ): ParsedPassEntry = assertNotNull(parsePassPasskeyFileOrNull(path, bytes))
        .withFallbackValues(::isTestDomain)

    /** Stands in for the public suffix list. */
    private fun isTestDomain(
        host: String,
    ): Boolean = host.endsWith(".com")

    /** An array in an array, [depth] deep. */
    private fun nested(
        depth: Int,
    ): Any = (1 until depth).fold<Int, Any>(listOf(0)) { inner, _ -> listOf(inner) }

    /** The unsigned integer 2^64 - 1. */
    private fun uint64Max(): ByteArray = byteArrayOf(0x1b) + ByteArray(8) { 0xff.toByte() }
}
