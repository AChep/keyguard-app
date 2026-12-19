package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2Extensions
import com.artemchep.keyguard.common.service.credentialexchange.model.CxfFido2HmacCredentials
import com.artemchep.keyguard.common.service.imports.impl.pass.ParsedPassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.PassPasskey
import com.artemchep.keyguard.common.service.imports.impl.pass.parsePassEntry
import com.artemchep.keyguard.common.service.imports.impl.pass.withFallbackValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The passkeys of an entry: gopass `passkey:` lines, read into a [PassPasskey]
 * each, and the values they fill in. Whether Keyguard can sign with a key is
 * up to the import, see `PassImporterPasskeyTest`.
 */
class PassEntryPasskeyTest {
    @Test
    fun `a gopass passkey line is read into a passkey`() {
        val entry = parse("\n${gopassPasskeyLine("signCount" to JsonPrimitive(42))}\n")

        assertEquals(
            PassPasskey(
                rpId = "example.com",
                credentialId = GOPASS_CREDENTIAL_ID.toBase64Url(),
                userHandle = GOPASS_USER_HANDLE.toBase64Url(),
                userName = "alice",
                userDisplayName = "Alice",
                key = p256Pkcs8().toBase64Url(),
                coseAlgorithm = -7,
                counter = 42,
                creationDate = Instant.parse(GOPASS_CREATION_DATE),
            ),
            entry.passkeys.single(),
        )
        assertEquals(0, entry.invalidPasskeyCount)
        assertNull(entry.password)
        assertNull(entry.notes)
        assertEquals(ParsedPassEntry.Kind.Login, entry.kind)
    }

    @Test
    fun `members gopass may leave out are optional and unknown members are ignored`() {
        val json = gopassPasskeyJson(
            "userName" to null,
            "userDisplayName" to JsonPrimitive(" "),
            "userHandle" to null,
            "signCount" to null,
            "coseAlg" to null,
            "backupEligible" to null,
            "backupState" to null,
            "creationDate" to null,
            "addedLater" to buildJsonObject { put("x", 1) },
        )

        val passkey = parse("\npasskey: $json").passkeys.single()
        assertNull(passkey.coseAlgorithm)
        assertNull(passkey.userName)
        assertNull(passkey.userDisplayName)
        assertNull(passkey.userHandle)
        assertEquals(0, passkey.counter)
        assertNull(passkey.creationDate)
        assertNull(passkey.fido2Extensions)
    }

    @Test
    fun `a counter beyond the int range is capped`() {
        val passkey = parse("\n${gopassPasskeyLine("signCount" to JsonPrimitive(4_294_967_295))}")
            .passkeys
            .single()
        assertEquals(Int.MAX_VALUE, passkey.counter)
    }

    @Test
    fun `a creation date with an offset is read and one that does not read is unknown`() {
        val withOffset = parse("\n${gopassPasskeyLine("creationDate" to JsonPrimitive("2026-12-08T17:44:00+01:00"))}")
        assertEquals(Instant.parse(GOPASS_CREATION_DATE), withOffset.passkeys.single().creationDate)

        val broken = parse("\n${gopassPasskeyLine("creationDate" to JsonPrimitive("yesterday"))}")
        assertNull(broken.passkeys.single().creationDate)
        assertEquals(0, broken.invalidPasskeyCount)
    }

    @Test
    fun `the prf seeds are kept in credential exchange form`() {
        val extensions = buildJsonObject {
            putJsonObject("hmacCredentials") {
                put("algorithm", "hmac-sha256")
                put("credWithUV", "c2VlZC13aXRoLXV2")
                put("credWithoutUV", "c2VlZC13aXRob3V0LXV2")
            }
        }

        val passkey = parse("\n${gopassPasskeyLine("fido2Extensions" to extensions)}").passkeys.single()
        assertEquals(
            CxfFido2Extensions(
                hmacCredentials = CxfFido2HmacCredentials(
                    algorithm = "hmac-sha256",
                    credWithUv = "c2VlZC13aXRoLXV2",
                    credWithoutUv = "c2VlZC13aXRob3V0LXV2",
                ),
            ),
            passkey.fido2Extensions,
        )
    }

    @Test
    fun `a passkey line that does not read is counted and never reaches the notes`() {
        val cases = mapOf<String, List<Pair<String, JsonElement?>>>(
            "Next version" to listOf("v" to JsonPrimitive(2)),
            "No version" to listOf("v" to null),
            "No relying party" to listOf("rpId" to null),
            "No credential id" to listOf("credentialId" to null),
            "No key" to listOf("key" to null),
            "Negative counter" to listOf("signCount" to JsonPrimitive(-1)),
            "Too long" to listOf("padding" to JsonPrimitive("x".repeat(16_384))),
        )
        val lines = cases.mapValues { (_, members) -> gopassPasskeyLine(*members.toTypedArray()) } +
            ("Not JSON" to "passkey: {\"v\":1,\"key\":\"${p256Pkcs8().toBase64Url()}\"")

        lines.forEach { (case, line) ->
            val entry = parse("\n$line\n")
            assertEquals(emptyList(), entry.passkeys, case)
            assertEquals(1, entry.invalidPasskeyCount, case)
            assertNull(entry.notes, case)
            assertEquals(ParsedPassEntry.Kind.UnusablePasskeys, entry.kind, case)
        }
    }

    @Test
    fun `the private key shows nowhere but in the passkey`() {
        val key = p256Pkcs8().toBase64Url()
        val text = listOf(
            "hunter2",
            gopassPasskeyLine(),
            "note",
            gopassPasskeyLine("v" to JsonPrimitive(2)),
            "Passkey: {\"key\":\"$key\"",
        ).joinToString("\n")

        val entry = parse(text)
        assertEquals("hunter2", entry.password)
        assertEquals("note", entry.notes)
        assertEquals(1, entry.passkeys.size)
        assertEquals(2, entry.invalidPasskeyCount)
        assertFalse(key in entry.toString(), "$entry")
    }

    @Test
    fun `several passkeys of an entry are read in line order`() {
        val text = listOf(
            "",
            gopassPasskeyLine("rpId" to JsonPrimitive("b.example.org")),
            "comment: two passkeys",
            gopassPasskeyLine(
                "rpId" to JsonPrimitive("a.example.com"),
                "credentialId" to JsonPrimitive(ByteArray(32) { 9 }.toBase64Url()),
            ),
        ).joinToString("\n")

        val entry = parse(text)
        assertEquals(listOf("b.example.org", "a.example.com"), entry.passkeys.map { it.rpId })
        assertEquals("two passkeys", entry.notes)
    }

    @Test
    fun `the parser retains distinct candidates for the same passkey until validation`() {
        val id = ByteArray(16) { 3 }
        val padded = Pair<String, JsonElement?>("credentialId", JsonPrimitive("${id.toBase64Url()}=="))
        val text = listOf(
            "",
            gopassPasskeyLine("credentialId" to JsonPrimitive(id.toBase64Url())),
            gopassPasskeyLine(padded),
            gopassPasskeyLine(padded),
            // The same id for another relying party is another passkey.
            gopassPasskeyLine(padded, "rpId" to JsonPrimitive("example.org")),
        ).joinToString("\n")

        val entry = parse(text)
        assertEquals(listOf("example.com", "example.com", "example.org"), entry.passkeys.map { it.rpId })
        assertEquals(2, entry.passkeys.distinctBy { it.identity }.size)
        assertEquals(0, entry.invalidPasskeyCount)
    }

    @Test
    fun `a passkey entry takes its username and website from its passkeys before its path`() {
        val text = listOf(
            "",
            gopassPasskeyLine("rpId" to JsonPrimitive("example.com")),
            gopassPasskeyLine(
                "rpId" to JsonPrimitive("example.org"),
                "userName" to JsonPrimitive("bob"),
                "credentialId" to JsonPrimitive(ByteArray(32) { 9 }.toBase64Url()),
            ),
        ).joinToString("\n")

        val entry = parse(text, path = listOf("passkeys", "login.example.net", "xavier"))
        assertEquals("alice", entry.username)
        assertEquals(listOf("https://example.com", "https://example.org"), entry.uris)
    }

    @Test
    fun `a passkey without a user name leaves the username to the path`() {
        val entry = parse(
            "\n${gopassPasskeyLine("userName" to JsonPrimitive(""))}",
            path = listOf("passkeys", "example.com", "xavier"),
        )
        assertEquals("xavier", entry.username)
        assertEquals(listOf("https://example.com"), entry.uris)
    }

    @Test
    fun `the lines of an entry win over its passkeys`() {
        val text = listOf(
            "hunter2",
            "user: carol",
            "url: https://login.example.com",
            gopassPasskeyLine(),
        ).joinToString("\n")

        val entry = parse(text, path = listOf("sites", "example.org"))
        assertEquals("carol", entry.username)
        assertEquals(listOf("https://login.example.com"), entry.uris)
        assertEquals(1, entry.passkeys.size)
    }

    @Test
    fun `an entry of passkeys that do not read is skipped before anything is filled in`() {
        val path = listOf("passkeys", "passkey.example.com", "xavier")
        val entry = parse("\n${gopassPasskeyLine("v" to JsonPrimitive(2))}\n", path = path)
        assertEquals(
            ParsedPassEntry(
                title = "xavier",
                folders = listOf("passkeys", "passkey.example.com"),
                invalidPasskeyCount = 1,
            ),
            entry,
        )
        assertEquals(ParsedPassEntry.Kind.UnusablePasskeys, entry.kind)

        // With notes, it is a secure note.
        val note = parse("\n${gopassPasskeyLine("v" to JsonPrimitive(2))}\nRecovery codes", path = path)
        assertEquals(ParsedPassEntry.Kind.SecureNote, note.kind)
        assertNull(note.username)
    }

    @Test
    fun `a passkey that the import leaves out fills nothing in`() {
        val read = assertNotNull(
            parsePassEntry(listOf("passkeys", "example.com", "xavier"), "\n${gopassPasskeyLine()}"),
        )

        val left = read
            .withImportedPasskeys(emptyList(), rejected = 1)
            .withFallbackValues(::isTestDomain)
        assertEquals(1, left.invalidPasskeyCount)
        assertEquals(ParsedPassEntry.Kind.UnusablePasskeys, left.kind)
        assertNull(left.username)
        assertTrue(left.uris.isEmpty())
    }

    private fun parse(
        text: String,
        path: List<String> = listOf("entry"),
    ): ParsedPassEntry = assertNotNull(parsePassEntry(path, text))
        .withFallbackValues(::isTestDomain)

    /** Stands in for the public suffix list. */
    private fun isTestDomain(
        host: String,
    ): Boolean = host.endsWith(".com") || host.endsWith(".org") || host.endsWith(".net")
}
