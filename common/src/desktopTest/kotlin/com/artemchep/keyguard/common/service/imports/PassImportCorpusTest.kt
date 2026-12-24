package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The pass stores of the [ImportCorpus], written by pass, gopass and
 * pass-import from the seeds in `fixtures/import-corpus/seed`. The values
 * below come from the seeds, not from the importer.
 */
class PassImportCorpusTest {
    @Test
    fun `pass-cli imports every entry as its seed says`() = runTest {
        val plan = ImportCorpus.successPlan("pass-cli")

        val entries = plan.entriesByPath()
        // `pass generate --in-place` made a new password; only its length is known.
        val generated = entries.getValue("Servers/db.example.com")
        assertEquals(24, generated.password?.length)
        assertNotEquals("Old-corpus-17", generated.password)
        assertEquals(
            PASS_CLI_ENTRIES,
            entries + ("Servers/db.example.com" to generated.copy(password = GENERATED)),
        )
        assertEquals(17, plan.folders.size)
        assertEquals(
            importSkips(
                ImportSkipReason.Otp to 1,
                ImportSkipReason.Attachment to 1,
                ImportSkipReason.Undecryptable to 1,
            ),
            plan.skips,
        )
        assertEquals(
            mapOf("Developer/legacy.example.com" to 1),
            plan.skips.titlesOf(ImportSkipReason.Otp),
        )
        assertEquals(mapOf("Misc/blob" to 1), plan.skips.titlesOf(ImportSkipReason.Attachment))
        assertEquals(
            mapOf("others/not-ours" to 1),
            plan.skips.titlesOf(ImportSkipReason.Undecryptable),
        )
        plan.assertVaultStorable()
    }

    @Test
    fun `a zip of the store folder imports as a zip of its content`() = runTest {
        val plain = ImportCorpus.successPlan("pass-cli")
        val wrapped = ImportCorpus.successPlan("pass-cli-wrapped")

        assertEquals(plain.entriesByPath(), wrapped.entriesByPath())
        assertEquals(plain.folderPaths(), wrapped.folderPaths())
        assertEquals(plain.skips, wrapped.skips)
    }

    @Test
    fun `pass-cli with the ed25519 key alone leaves the entries of the other keys`() = runTest {
        val plan = parsePassCli(ImportCorpus.PASS_KEY_ED25519)

        assertEquals(
            PASS_CLI_ENTRIES.keys - RSA_ONLY_PATHS,
            plan.entriesByPath().keys,
        )
        assertEquals(14, plan.folders.size)
        assertEquals(
            importSkips(
                ImportSkipReason.Otp to 1,
                ImportSkipReason.Attachment to 1,
                ImportSkipReason.Undecryptable to 4,
            ),
            plan.skips,
        )
        assertEquals(
            (RSA_ONLY_PATHS + "others/not-ours").associateWith { 1 },
            plan.skips.titlesOf(ImportSkipReason.Undecryptable),
        )
    }

    @Test
    fun `pass-cli with the RSA key alone opens only its entries`() = runTest {
        val plan = parsePassCli(ImportCorpus.PASS_KEY_RSA)

        // `work/hidden.example.org` hides its recipient: every key is tried.
        assertEquals(
            PASS_CLI_ENTRIES.filterKeys { it in RSA_ONLY_PATHS || it == "shared/wiki.example.com" },
            plan.entriesByPath(),
        )
        assertEquals(
            setOf("work", "work/projects", "work/projects/ci", "shared"),
            plan.folderPaths().toSet(),
        )
        assertEquals(importSkips(ImportSkipReason.Undecryptable to 24), plan.skips)
    }

    @Test
    fun `pass-cli without keys requires one and lists the recipients of the store`() = runTest {
        val result = ImportCorpus.parse(ImportCorpus.manifestRow("pass-cli"), gpgPrivateKeys = emptyList())

        val error = assertIs<ImportError.GpgKeyRequired>(assertIs<ImportResult.Failure>(result).error)
        // The fourth is the throw-away key of `others`, new on every regeneration.
        assertEquals(4, error.recipients.size, "${error.recipients}")
        assertEquals(ED25519_FINGERPRINT, error.recipients.first())
        assertTrue(
            error.recipients.containsAll(
                listOf(ED25519_FINGERPRINT, RSA_FINGERPRINT, "pass-rsa3072@example.org"),
            ),
            "${error.recipients}",
        )
    }

    @Test
    fun `gopass imports every entry as its steps say`() = runTest {
        val plan = ImportCorpus.successPlan("gopass")

        val entries = plan.entriesByPath()
        // `gopass generate` made a new password; only its length is known.
        val generated = entries.getValue("misc/gen.example.net")
        assertEquals(20, generated.password?.length)
        assertNotEquals("Gp-old-8", generated.password)
        assertEquals(
            GOPASS_ENTRIES,
            entries + ("misc/gen.example.net" to generated.copy(password = GENERATED)),
        )
        assertEquals(9, plan.folders.size)
        assertEquals(importSkips(ImportSkipReason.Attachment to 1), plan.skips)
        assertEquals(
            mapOf("files/recovery.bin" to 1),
            plan.skips.titlesOf(ImportSkipReason.Attachment),
        )
        plan.assertVaultStorable()
    }

    @Test
    fun `a gopass passkey imports onto a login of its own`() = runTest {
        val plan = ImportCorpus.successPlan("gopass")

        // `gopass passkey create` made the key, the user handle and the id.
        val passkeys = plan.items
            .filter { it.request.fido2Credentials.isNotEmpty() }
            .map { it.request }
        val passkey = passkeys.single().fido2Credentials.single()
        assertEquals("xavier", passkeys.single().title)
        assertEquals("passkey.example.com", passkey.rpId)
        assertNull(passkey.rpName)
        assertEquals("xavier", passkey.userName)
        assertEquals("xavier", passkey.userDisplayName)
        assertEquals(0, passkey.counter)
        assertTrue(passkey.discoverable)
        assertEquals("ECDSA", passkey.keyAlgorithm)
        assertEquals("P-256", passkey.keyCurve)
        // gopass dates a passkey to the second it made it.
        assertNotEquals(IMPORT_TEST_NOW, passkey.creationDate)
        assertEquals(0, passkey.creationDate.nanosecondsOfSecond)
    }

    @Test
    fun `pass-import imports every entry as its csv says`() = runTest {
        val plan = ImportCorpus.successPlan("pass-import")

        assertEquals(PASS_IMPORT_ENTRIES, plan.entriesByPath())
        assertEquals(setOf("Email", "Developer"), plan.folderPaths().toSet())
        assertEquals(importSkips(), plan.skips)
    }

    private suspend fun parsePassCli(
        key: String,
    ): ImportPlan {
        val result = ImportCorpus.parse(
            row = ImportCorpus.manifestRow("pass-cli"),
            gpgPrivateKeys = ImportCorpus.passKeys(key),
        )
        return assertIs<ImportResult.Success>(result, "$result").plan
    }
}

/** What an imported entry holds. */
private data class PassCorpusEntry(
    val password: String? = null,
    val username: String? = null,
    val uris: List<String> = emptyList(),
    val totp: String? = null,
    val notes: String? = null,
    val type: DSecret.Type = DSecret.Type.Login,
)

/** Stands for a password the tool generated. */
private const val GENERATED = "<generated>"

private const val ED25519_FINGERPRINT = "A430DA6D3FF76C984DCF0A77C09936F120DF57A7"
private const val RSA_FINGERPRINT = "A2CC195DAF7652CB98D864797A2285CE2377AA87"

/** The entries of `pass-cli` encrypted for the RSA key alone. */
private val RSA_ONLY_PATHS = setOf(
    "work/vpn.example.com",
    "work/projects/ci/deploy-token",
    "work/hidden.example.org",
)

private val PASS_CLI_ENTRIES = mapOf(
    "Banking/example-bank" to PassCorpusEntry(password = "Bank-corpus-1"),
    "Email/mail.example.com" to PassCorpusEntry(
        password = "Mail-corpus-2",
        username = "alice",
        uris = listOf("https://mail.example.com/login"),
    ),
    "Social/forum.example.org" to PassCorpusEntry(
        password = "Forum-corpus-3",
        username = "bob",
        uris = listOf("https://forum.example.org/"),
        notes = "email: bob@example.org",
    ),
    "Social/chat.example.net" to PassCorpusEntry(
        password = "Chat-corpus-4",
        username = "carol",
        uris = listOf("https://chat.example.net", "https://m.chat.example.net"),
    ),
    "Shopping/store.example.com" to PassCorpusEntry(
        password = "Store-corpus-5",
        username = "dave@example.com",
        uris = listOf("https://store.example.com"),
    ),
    "2fa/example.com" to PassCorpusEntry(
        uris = listOf("https://example.com"),
        totp = "otpauth://totp/Example:carol%40example.com" +
            "?secret=2V5CBPD2YOFH6Q7QZE4JZI3HYM6JNSS5&issuer=Example",
    ),
    "Developer/git.example.org" to PassCorpusEntry(
        password = "Git-corpus-7",
        username = "erin",
        uris = listOf("https://git.example.org"),
        totp = "otpauth://totp/git.example.org:erin?secret=NC56PYJHAI5CVCCW4EZZEW66ZX6CBJFS" +
            "&issuer=git.example.org&algorithm=SHA1&digits=6&period=30",
    ),
    "Developer/ci.example.net" to PassCorpusEntry(
        password = "Ci-corpus-8",
        username = "frank",
        uris = listOf("https://ci.example.net"),
        totp = "2KEUN7HLWXWEEN5MCCNH4RIZID673MUC",
    ),
    "Developer/legacy.example.com" to PassCorpusEntry(
        password = "Legacy-corpus-9",
        uris = listOf("https://legacy.example.com"),
        notes = "totp: 1890-not-base32",
    ),
    "Notes/wifi" to PassCorpusEntry(
        notes = "Home Wi-Fi\nSSID: corpus-net\nKey: correct-horse-corpus",
        type = DSecret.Type.SecureNote,
    ),
    "Notes/alarm" to PassCorpusEntry(
        password = "1234-corpus",
        notes = "Panel in the hallway.\nCode changes yearly.",
    ),
    "Email/webmail.example.org" to PassCorpusEntry(
        password = "Webmail-corpus-12",
        username = "grace",
        uris = listOf("https://webmail.example.org"),
    ),
    "Email/news.example.com" to PassCorpusEntry(
        password = "News-corpus-13",
        username = "nick",
        uris = listOf("https://news.example.com"),
    ),
    "Shopping/market.example.org" to PassCorpusEntry(
        password = "Market-corpus-14",
        username = "olivia",
        uris = listOf("https://market.example.org"),
        notes = "pass: Market-old-14",
    ),
    "Servers/backup-box" to PassCorpusEntry(
        password = "Backup-corpus-15",
        username = "root",
        notes = """
            Rotate every 90 days.
              Indented line kept as is.

            Second paragraph: after a blank line.
        """.trimIndent(),
    ),
    "Servers/intranet.example.com" to PassCorpusEntry(
        password = "Intranet-corpus-16",
        username = "judy",
        uris = listOf("https://intranet.example.com"),
        notes = "Saved on Windows.",
    ),
    "Servers/db.example.com" to PassCorpusEntry(
        password = GENERATED,
        username = "mallory",
        uris = listOf("https://db.example.com:5432"),
    ),
    "Persönlich/Bücherei" to PassCorpusEntry(
        password = "Pässwörd-日本-18",
        username = "kätchen",
        notes = "Notiz: Grüße aus Köln — 東京 🔑",
    ),
    "example.net/heidi" to PassCorpusEntry(
        password = "Heidi-corpus-19",
        username = "heidi",
        uris = listOf("https://example.net"),
    ),
    "websites/shop.example.com/ivan@example.com" to PassCorpusEntry(
        password = "Shop-corpus-20",
        username = "ivan@example.com",
        uris = listOf("https://shop.example.com"),
    ),
    "Misc/empty" to PassCorpusEntry(),
    "Misc/armored.example.com" to PassCorpusEntry(
        password = "Armored-corpus-22",
        username = "peggy",
        uris = listOf("https://armored.example.com"),
    ),
    "work/vpn.example.com" to PassCorpusEntry(
        password = "Vpn-corpus-24",
        username = "quentin",
        uris = listOf("https://vpn.example.com", "https://vpn.example.com/portal"),
    ),
    "work/projects/ci/deploy-token" to PassCorpusEntry(
        password = "Deploy-corpus-25",
        username = "ci-bot",
    ),
    "work/hidden.example.org" to PassCorpusEntry(
        password = "Hidden-corpus-26",
        username = "rupert",
        uris = listOf("https://hidden.example.org"),
    ),
    "shared/wiki.example.com" to PassCorpusEntry(
        password = "Wiki-corpus-27",
        username = "team",
        uris = listOf("https://wiki.example.com"),
    ),
)

private val GOPASS_ENTRIES = mapOf(
    "email/mail.example.com" to PassCorpusEntry(
        password = "Gp-mail-1",
        username = "alice",
        uris = listOf("https://mail.example.com"),
    ),
    "servers/db.example.org" to PassCorpusEntry(
        password = "Gp-db-2",
        username = "dbadmin",
        uris = listOf("https://db.example.org"),
        notes = """
            port: 5432
            tags:
              - prod
              - eu
        """.trimIndent(),
    ),
    "social/forum.example.net" to PassCorpusEntry(
        password = "Gp-forum-3",
        username = "bob",
        uris = listOf("https://forum.example.net/login"),
    ),
    "dev/git.example.com" to PassCorpusEntry(
        password = "Gp-git-4",
        username = "carol",
        uris = listOf("https://git.example.com"),
        totp = "otpauth://totp/git.example.com:carol" +
            "?secret=THRTVGUS7NMB4PPFXR6WVRDS4ZATVBHZ&issuer=git.example.com",
    ),
    "dev/ci.example.org" to PassCorpusEntry(
        password = "Gp-ci-5",
        username = "dave",
        uris = listOf("https://ci.example.org"),
        totp = "FWEBXB3VVLLUKII5QVBJTEF3WFFJX2QU",
    ),
    "dev/vault.example.net" to PassCorpusEntry(
        password = "Gp-vault-6",
        username = "erin",
        uris = listOf("https://vault.example.net"),
        totp = "otpauth://totp/vault.example.net:erin" +
            "?secret=3DXX7NAU6M644RN3BRENLGY3LFDP3TY5&issuer=vault.example.net",
    ),
    "websites/shop.example.com/walter" to PassCorpusEntry(
        password = "Gp-shop-7",
        username = "walter",
        uris = listOf("https://shop.example.com/login"),
    ),
    "misc/gen.example.net" to PassCorpusEntry(
        password = GENERATED,
        username = "zed",
        uris = listOf("https://gen.example.net"),
    ),
    // Its passkey names the account and the site.
    "passkeys/passkey.example.com/xavier" to PassCorpusEntry(
        username = "xavier",
        uris = listOf("https://passkey.example.com"),
    ),
)

private val PASS_IMPORT_ENTRIES = mapOf(
    "Email/Mail" to PassCorpusEntry(
        password = "Pi-mail-1",
        username = "henry",
        uris = listOf("https://mail.example.com"),
        notes = "email: henry@example.com\nFirst line\nsecond line",
    ),
    "Developer/Git" to PassCorpusEntry(
        password = "Pi-git-2",
        username = "irene",
        uris = listOf("https://git.example.org"),
        totp = "otpauth://totp/git.example.org:irene" +
            "?secret=3XS2FSJMPNVCMKFS7QGFD2WYMWRTMXRJ&issuer=git.example.org",
    ),
    "Shop Account" to PassCorpusEntry(
        password = "Pi-shop-3",
        username = "jack@example.net",
        uris = listOf("https://shop.example.net/"),
    ),
)

/** Every item by its path in the store: its folders and its title. */
private fun ImportPlan.entriesByPath(): Map<String, PassCorpusEntry> {
    val pathByKey = folders.map { it.key }.zip(folderPaths()).toMap()
    return items.associate { item ->
        val request = item.request
        val path = listOfNotNull(item.folderKey?.let(pathByKey::getValue), request.title)
            .joinToString(separator = "/")
        path to PassCorpusEntry(
            password = request.login.password,
            username = request.login.username,
            uris = request.uris.map { it.uri },
            totp = request.login.totp,
            notes = request.note,
            type = requireNotNull(request.type),
        )
    }
}
