package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgTestKeyFixtures
import com.artemchep.keyguard.common.service.crypto.publicKeyArmoredOf
import com.artemchep.keyguard.nativecrypto.NativeCryptoOpenPgp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/**
 * Stores built here, encrypted with Keyguard's own OpenPGP and zipped as a
 * user would. `PassImportCorpusTest` checks stores written by the real tools,
 * and `PassImporterPasskeyTest` the passkeys.
 */
@Suppress("TooManyFunctions") // One test per importer rule and the helpers that build a store.
class PassImporterTest {
    private val service = importTestService()

    private val keyA = GpgOpenPgpPrivateKey(GpgTestKeyFixtures.CV25519)
    private val keyB = GpgOpenPgpPrivateKey(GpgTestKeyFixtures.RSA)
    private val publicA = GpgOpenPgpPublicKey(publicKeyArmoredOf(GpgTestKeyFixtures.CV25519))
    private val publicB = GpgOpenPgpPublicKey(publicKeyArmoredOf(GpgTestKeyFixtures.RSA))

    @Test
    fun `a hidden wrapper folder is stripped and hidden paths are ignored`() = runTest {
        val plan = parsePlan(
            ".password-store/.gpg-id" to "KEY-A\n".encodeToByteArray(),
            ".password-store/.gitattributes" to "*.gpg diff=gpg\n".encodeToByteArray(),
            ".password-store/.git/objects/x.gpg" to encrypt("Git-1"),
            ".password-store/.extensions/ext.gpg" to encrypt("Ext-1"),
            ".password-store/Email/.hidden.gpg" to encrypt("Hidden-1"),
            ".password-store/Email/readme.txt" to "not an entry".encodeToByteArray(),
            ".password-store/Email/mail.example.com.gpg" to encrypt("Mail-1\nlogin: alice\n"),
            "__MACOSX/.password-store/Email/._mail.example.com.gpg" to "AppleDouble".encodeToByteArray(),
        )

        assertEquals(listOf("Email"), plan.folderPaths())
        val item = plan.items.single()
        assertEquals("mail.example.com", item.request.title)
        assertEquals("Mail-1", item.request.login.password)
        assertEquals(plan.folders.single().key, item.folderKey)
        assertEquals(importSkips(), plan.skips)
    }

    @Test
    fun `a top folder that holds a gpg-id is stripped`() = runTest {
        val plan = parsePlan(
            "root/.gpg-id" to "0xC09936F120DF57A7\n".encodeToByteArray(),
            "root/.public-keys/0xC09936F120DF57A7" to "public key".encodeToByteArray(),
            "root/dev/git.example.com.gpg" to encrypt("Git-1"),
        )

        assertEquals(listOf("dev"), plan.folderPaths())
        assertEquals("git.example.com", plan.items.single().request.title)
    }

    @Test
    fun `a top folder of a store is kept as a folder`() = runTest {
        val plan = parsePlan(
            "Work/site.example.com.gpg" to encrypt("Site-1"),
        )

        assertEquals(listOf("Work"), plan.folderPaths())
    }

    @Test
    fun `folders are planned only for the entries that become items`() = runTest {
        val plan = parsePlan(
            "Files/blob.gpg" to encrypt(byteArrayOf(0x50, 0x4B, 0x00, 0x01)),
            "Foreign/other.gpg" to encrypt("Other-1", publicB),
            "Passkeys/example.com/alice.gpg" to encrypt("\n" + """passkey: {"id":"x"}""" + "\n"),
            "Sites/a.example.com.gpg" to encrypt("Site-1"),
        )

        assertEquals(listOf("Sites"), plan.folderPaths())
        assertEquals(listOf("a.example.com"), plan.items.map { it.request.title })
        assertEquals(
            importSkips(
                ImportSkipReason.Attachment to 1,
                ImportSkipReason.Passkey to 1,
                ImportSkipReason.Undecryptable to 1,
            ),
            plan.skips,
        )
    }

    @Test
    fun `entries for another key and age entries are undecryptable`() = runTest {
        val plan = parsePlan(
            "mine.gpg" to encrypt("Mine-1"),
            "work/theirs.gpg" to encrypt("Theirs-1", publicB),
            "not-openpgp.gpg" to "plain text".encodeToByteArray(),
            "work/aged.age" to "age-encryption.org/v1\n".encodeToByteArray(),
            ".passage/hidden.age" to "age-encryption.org/v1\n".encodeToByteArray(),
        )

        assertEquals(listOf("mine"), plan.items.map { it.request.title })
        assertEquals(3, plan.skips[ImportSkipReason.Undecryptable])
        assertEquals(
            mapOf("work/theirs" to 1, "not-openpgp" to 1, "work/aged" to 1),
            plan.skips.titlesOf(ImportSkipReason.Undecryptable),
        )
    }

    @Test
    fun `an entry is decrypted by any of the keys`() = runTest {
        val plan = parsePlan(
            "a.gpg" to encrypt("A-1", publicA),
            "b.gpg" to encrypt("B-1", publicB),
            "both.gpg" to encrypt("Both-1", publicA, publicB),
            keys = listOf(keyA, keyB),
        )

        assertEquals(
            listOf("A-1", "B-1", "Both-1"),
            plan.items.map { it.request.login.password },
        )
        assertEquals(importSkips(), plan.skips)
    }

    @Test
    fun `binary files passkeys and unusable one-time passwords are counted`() = runTest {
        val plan = parsePlan(
            "files/recovery.bin.gpg" to encrypt(
                """

                    Content-Disposition: attachment; filename="recovery.bin"
                    Content-Transfer-Encoding: Base64

                    AAEC
                """.trimIndent() + "\n",
            ),
            "files/raw.gpg" to encrypt(byteArrayOf(0x00, 0x01, 0x02)),
            "passkeys/example.com/alice.gpg" to encrypt("\n" + """passkey: {"id":"x"}""" + "\n"),
            "sites/login.example.com.gpg" to encrypt(
                """
                    Login-1
                    user: bob
                    passkey: {"id":"y"}
                    totp: 1890-not-base32
                """.trimIndent() + "\n",
            ),
        )

        val item = plan.items.single()
        assertEquals("login.example.com", item.request.title)
        assertEquals("bob", item.request.login.username)
        assertNull(item.request.login.totp)
        assertEquals("totp: 1890-not-base32", item.request.note)
        assertEquals(
            importSkips(
                ImportSkipReason.Attachment to 2,
                ImportSkipReason.Passkey to 2,
                ImportSkipReason.Otp to 1,
            ),
            plan.skips,
        )
    }

    @Test
    fun `logins and notes keep their values`() = runTest {
        val plan = parsePlan(
            "Email/mail.example.com.gpg" to encrypt(
                """
                    Mail-1
                    login: alice
                    url: https://mail.example.com/login
                    otpauth://totp/Mail:alice?secret=$SECRET&issuer=Mail
                    Recovery codes below.
                """.trimIndent() + "\n",
            ),
            "Notes/wifi.gpg" to encrypt(
                listOf("", "SSID: home-net", "Key: correct-horse").joinToString("\n", postfix = "\n"),
            ),
            "example.net/heidi.gpg" to encrypt("Heidi-1\n"),
            "Misc/empty.gpg" to encrypt(""),
        )

        val byTitle = plan.items.associateBy { it.request.title }
        val mail = byTitle.getValue("mail.example.com").request
        assertEquals(DSecret.Type.Login, mail.type)
        assertEquals("Mail-1", mail.login.password)
        assertEquals("alice", mail.login.username)
        assertEquals(listOf("https://mail.example.com/login"), mail.uris.map { it.uri })
        assertEquals("otpauth://totp/Mail:alice?secret=$SECRET&issuer=Mail", mail.login.totp)
        assertEquals("Recovery codes below.", mail.note)

        val wifi = byTitle.getValue("wifi").request
        assertEquals(DSecret.Type.SecureNote, wifi.type)
        assertEquals("SSID: home-net\nKey: correct-horse", wifi.note)

        // The folder is a domain and the file name is not.
        val heidi = byTitle.getValue("heidi").request
        assertEquals("heidi", heidi.login.username)
        assertEquals(listOf("https://example.net"), heidi.uris.map { it.uri })

        val empty = byTitle.getValue("empty").request
        assertEquals(DSecret.Type.Login, empty.type)
        assertNull(empty.login.password)
        assertNull(empty.note)

        assertEquals(
            listOf("Email", "Notes", "example.net", "Misc"),
            plan.folderPaths(),
        )
        plan.assertVaultStorable()
    }

    @Test
    fun `a store without keys requires one and lists its recipients`() = runTest {
        val archive = zipPassStore(
            ".gpg-id" to ("""
                # The store's own key
                KEY-A

                alice@example.com # her laptop
            """.trimIndent() + "\n").encodeToByteArray(),
            "work/.gpg-id" to "KEY-A\nKEY-B\n".encodeToByteArray(),
            "work/vpn.gpg" to encrypt("Vpn-1"),
        )

        assertEquals(
            ImportResult.Failure(
                ImportError.GpgKeyRequired(listOf("KEY-A", "alice@example.com", "KEY-B")),
            ),
            parse(archive, keys = emptyList()),
        )
    }

    @Test
    fun `a store none of the keys decrypts requires one`() = runTest {
        val archive = zipPassStore(
            ".gpg-id" to ("""
                KEY-1
                KEY-2
                KEY-3
                KEY-4
                KEY-5
                KEY-6
            """.trimIndent() + "\n").encodeToByteArray(),
            "a.gpg" to encrypt("A-1", publicB),
            "b.gpg" to encrypt("B-1", publicB),
            "c.age" to "age-encryption.org/v1\n".encodeToByteArray(),
        )

        assertEquals(
            ImportResult.Failure(
                ImportError.GpgKeyRequired(listOf("KEY-1", "KEY-2", "KEY-3", "KEY-4", "KEY-5")),
            ),
            parse(archive, keys = listOf(keyA)),
        )
    }

    @Test
    fun `a plaintext larger than a decryption holds is skipped as a file`() = runTest {
        val plan = parsePlan(
            "small.gpg" to encrypt("Small-1"),
            "large.gpg" to encrypt(ByteArray(NativeCryptoOpenPgp.MAX_IN_MEMORY_PLAINTEXT_BYTES + 1)),
        )

        assertEquals(listOf("small"), plan.items.map { it.request.title })
        assertEquals(mapOf("large" to 1), plan.skips.titlesOf(ImportSkipReason.Attachment))
        assertEquals(0, plan.skips[ImportSkipReason.Undecryptable])
    }

    @Test
    fun `an archive without entries or a file that is no archive is not a store`() = runTest {
        assertEquals(
            ImportResult.Failure(ImportError.Parse),
            parse(zipPassStore("notes.txt" to "hello".encodeToByteArray()), keys = listOf(keyA)),
        )
        assertEquals(
            ImportResult.Failure(ImportError.Parse),
            parse("name,url\n".encodeToByteArray(), keys = listOf(keyA)),
        )
    }

    private suspend fun parsePlan(
        vararg entries: Pair<String, ByteArray>,
        keys: List<GpgOpenPgpPrivateKey> = listOf(keyA),
    ): ImportPlan {
        val result = parse(zipPassStore(*entries), keys)
        return assertIs<ImportResult.Success>(result, "$result").plan
    }

    private suspend fun parse(
        archive: ByteArray,
        keys: List<GpgOpenPgpPrivateKey>,
    ): ImportResult = service.parse(
        format = ImportFormatId.Pass,
        input = BytesImportInput(archive),
        gpgPrivateKeys = keys,
        now = IMPORT_TEST_NOW,
    )

    private fun encrypt(
        text: String,
        vararg publicKeys: GpgOpenPgpPublicKey,
    ): ByteArray = encrypt(text.encodeToByteArray(), *publicKeys)

    private fun encrypt(
        bytes: ByteArray,
        vararg publicKeys: GpgOpenPgpPublicKey,
    ): ByteArray = encryptPassEntry(bytes, publicKeys.toList().ifEmpty { listOf(publicA) })

    private companion object {
        const val SECRET = "JBSWY3DPEHPK3PXP"
    }
}
