package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.crypto.SshKeyImportError
import com.artemchep.keyguard.common.service.crypto.SshKeyImportResult
import com.artemchep.keyguard.common.service.export.impl.JsonExportServiceImpl
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_FINGERPRINT
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_PRIVATE_KEY
import com.artemchep.keyguard.common.service.sshagent.TEST_ED25519_PUBLIC_KEY
import com.artemchep.keyguard.crypto.NativeSshKeyImportService
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.fakeSshKeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class BitwardenJsonImporterTest {
    @Test
    fun `plain export maps logins with every member`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = PLAIN_EXPORT,
        )
        plan.assertVaultStorable()
        assertEquals(listOf("Work", "Email"), plan.folders.map { it.title })

        val byTitle = plan.items.associateBy { it.request.title }
        val login = byTitle.getValue("Mail")
        assertEquals(plan.folders[1].key, login.folderKey)
        assertEquals(DSecret.Type.Login, login.request.type)
        assertEquals(true, login.request.favorite)
        assertEquals(true, login.request.reprompt)
        assertEquals(listOf("work"), login.request.tags)
        assertEquals(
            listOf(
                DSecret.Uri("https://mail.test", DSecret.Uri.MatchType.Host),
                DSecret.Uri("androidapp://com.mail", null),
            ),
            login.request.uris,
        )
        assertEquals("alice", login.request.login.username)
        assertEquals("secret", login.request.login.password)
        assertEquals("otpauth://totp/Mail?secret=JBSWY3DPEHPK3PXP", login.request.login.totp)
        assertEquals(
            listOf(
                DSecret.Field("PIN", "1234", type = DSecret.Field.Type.Hidden),
                DSecret.Field("Flag", "true", type = DSecret.Field.Type.Boolean),
                DSecret.Field(
                    "Login",
                    null,
                    linkedId = DSecret.Field.LinkedId.Login_Username,
                    type = DSecret.Field.Type.Linked,
                ),
            ),
            login.request.fields,
        )
        val passkey = login.request.fido2Credentials.single()
        assertEquals("cred-id", passkey.credentialId)
        assertEquals("mail.test", passkey.rpId)
        assertEquals(3, passkey.counter)
        assertEquals(true, passkey.discoverable)
    }

    @Test
    fun `plain export maps notes cards identities ssh keys and skips`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = PLAIN_EXPORT,
        )
        val byTitle = plan.items.associateBy { it.request.title }
        val note = byTitle.getValue("Wi-Fi")
        assertEquals(DSecret.Type.SecureNote, note.request.type)
        assertEquals("the password is 42", note.request.note)
        assertEquals(plan.folders[0].key, note.folderKey)

        val card = byTitle.getValue("Visa")
        assertEquals(DSecret.Type.Card, card.request.type)
        assertEquals("4111111111111111", card.request.card.number)
        assertEquals("12", card.request.card.expMonth)

        val identity = byTitle.getValue("Me")
        assertEquals(DSecret.Type.Identity, identity.request.type)
        assertEquals("Alice", identity.request.identity.firstName)
        assertEquals("alice@mail.test", identity.request.identity.email)

        val ssh = byTitle.getValue("Server")
        assertEquals(DSecret.Type.SshKey, ssh.request.type)
        assertEquals("ssh-ed25519 AAAA", ssh.request.sshKey.publicKey)
        assertEquals("SHA256:abc", ssh.request.sshKey.fingerprint)

        // What a new item cannot carry is counted, attributed to its item.
        assertEquals(2, plan.skips[ImportSkipReason.PasswordHistory])
        assertEquals(mapOf("Mail" to 2), plan.skips.titlesOf(ImportSkipReason.PasswordHistory))
        assertEquals(1, plan.skips[ImportSkipReason.Attachment])
        assertEquals(1, plan.skips[ImportSkipReason.Item])
        assertEquals(mapOf("Future type" to 1), plan.skips.titlesOf(ImportSkipReason.Item))
    }

    @Test
    fun `a protected export with fewer iterations than a login allows decrypts`() = runTest {
        val plan = parseImportPlan(ImportFormatId.Bitwarden, PROTECTED_EXPORT, password = "hunter2")
        assertEquals(listOf("Doc"), plan.items.map { it.request.title })
    }

    @Test
    fun `organization collections become folders`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {
                  "encrypted": false,
                  "collections": [{"id": "c1", "name": "Shared/Team"}],
                  "items": [{"type": 2, "name": "Doc", "collectionIds": ["c1"], "secureNote": {"type": 0}}]
                }
            """.trimIndent(),
        )
        assertEquals(listOf("Shared", "Team"), plan.folders.map { it.title })
        assertEquals(plan.folders[1].key, plan.items.single().folderKey)
    }

    @Test
    fun `a keyguard export imports back`() = runTest {
        val exported = JsonExportServiceImpl(Json).export(
            organizations = emptyList(),
            collections = emptyList(),
            folders = emptyList(),
            ciphers = listOf(
                createSecret(
                    id = "login",
                    name = "Login",
                    favorite = true,
                    tags = listOf("tag"),
                    notes = "note",
                    uris = listOf(DSecret.Uri("https://site.test", DSecret.Uri.MatchType.Exact)),
                    login = DSecret.Login(username = "u", password = "p"),
                    links = listOf(DSecret.Link("00000000-0000-0000-0000-000000000001")),
                ),
                createSecret(
                    id = "gpg",
                    name = "Key",
                    type = DSecret.Type.GpgKey,
                    gpgKey = DSecret.GpgKey(
                        privateKeyArmored = "PRIVATE",
                        publicKeyArmored = "PUBLIC",
                        fingerprint = "ABCD",
                    ),
                ),
            ),
        )

        val plan = parseImportPlan(ImportFormatId.Bitwarden, exported)
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, plan.skips.toString())
        val (login, gpg) = plan.items.map { it.request }
        assertEquals("Login", login.title)
        assertEquals(true, login.favorite)
        assertEquals(listOf("tag"), login.tags)
        assertEquals("note", login.note)
        assertEquals(listOf(DSecret.Uri("https://site.test", DSecret.Uri.MatchType.Exact)), login.uris)
        assertEquals("u", login.login.username)
        assertEquals("p", login.login.password)
        // Links point at items of the source account and are not carried.
        assertTrue(login.fields.isEmpty())

        assertEquals(DSecret.Type.GpgKey, gpg.type)
        assertEquals("PRIVATE", gpg.gpgKey.privateKeyArmored)
    }

    @Test
    fun `hostile kdf settings and account encryption are refused`() = runTest {
        val tooExpensive = """
            {"encrypted": true, "passwordProtected": true, "salt": "s", "kdfType": 0,
             "kdfIterations": 2000000000, "encKeyValidation_DO_NOT_EDIT": "2.a|b|c", "data": "2.a|b|c"}
        """.trimIndent()
        assertEquals(
            ImportResult.Failure(ImportError.UnsupportedEncryption),
            parseImport(ImportFormatId.Bitwarden, tooExpensive, password = "x"),
        )
        val accountEncrypted = """{"encrypted": true, "encKeyValidation_DO_NOT_EDIT": "2.a|b|c", "items": []}"""
        assertEquals(
            ImportResult.Failure(ImportError.UnsupportedEncryption),
            parseImport(ImportFormatId.Bitwarden, accountEncrypted, password = "x"),
        )
    }

    @Test
    fun `json behind a byte-order mark and whitespace is told apart from csv`() = runTest {
        val json = """{"encrypted": false, "items": [{"type": 2, "name": "Doc", "secureNote": {"type": 0}}]}"""
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = "﻿\n  $json",
        )
        assertEquals(listOf("Doc"), plan.items.map { it.request.title })
        assertEquals("Bitwarden", plan.source.displayName)
    }

    @Test
    fun `archived and trashed items keep their state`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"type": 2, "name": "Live", "secureNote": {"type": 0}, "deletedDate": null},
                  {"type": 2, "name": "Old", "secureNote": {"type": 0}, "archivedDate": "2026-01-01T00:00:00Z"},
                  {"type": 2, "name": "Gone", "secureNote": {"type": 0}, "deletedDate": "2026-01-02T00:00:00Z"}
                ]}
            """.trimIndent(),
        )
        assertEquals(
            listOf(
                Triple("Live", false, false),
                Triple("Old", true, false),
                Triple("Gone", false, true),
            ),
            plan.items.map { Triple(it.request.title, it.archived, it.trashed) },
        )
    }

    @Test
    fun `ssh bookmarks and certificate survive export and import`() = runTest {
        val bookmarks = listOf(
            DSecret.SshKey.Bookmark(name = "GitHub", url = "ssh://git@github.com"),
            DSecret.SshKey.Bookmark(name = null, url = "ssh://example.com"),
        )
        val certificate = "ssh-ed25519-cert-v01@openssh.com AAAA"
        val userField = DSecret.Field(name = "Host", value = "example.com", type = DSecret.Field.Type.Text)
        val exported = JsonExportServiceImpl(Json).export(
            organizations = emptyList(),
            collections = emptyList(),
            folders = emptyList(),
            ciphers = listOf(
                createSecret(
                    id = "ssh",
                    type = DSecret.Type.SshKey,
                    fields = listOf(userField),
                ).copy(
                    sshKey = DSecret.SshKey(
                        privateKey = "private",
                        publicKey = "ssh-ed25519 AAAA",
                        fingerprint = "SHA256:abc",
                        certificate = certificate,
                        bookmarks = bookmarks,
                    ),
                ),
            ),
        )
        val plan = parseImportPlan(ImportFormatId.Bitwarden, exported)
        plan.assertVaultStorable()
        val request = plan.items.single().request
        assertEquals(DSecret.Type.SshKey, request.type)
        // The importer gives unnamed custom fields its default label.
        assertEquals(bookmarks.map { it.copy(name = it.name ?: "Field") }, request.sshKey.bookmarks)
        assertEquals(certificate, request.sshKey.certificate)
        assertEquals(listOf(userField), request.fields)
    }

    @Test
    fun `complete ssh keys and items without one are copied as they are`() = runTest {
        // The source is a vault whose items are already SSH keys: keep them as
        // they were, even a key this version cannot read.
        val service = FakeSshKeyImportService(error = IllegalStateException("Must not convert"))
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"type": 5, "name": "Unreadable", "sshKey": {"privateKey": "not a key",
                    "publicKey": "ssh-ed25519 AAAA comment", "keyFingerprint": "SHA256:abc"}},
                  {"type": 5, "name": "Empty"}
                ]}
            """.trimIndent(),
            sshKeyImportService = service,
        )
        plan.assertVaultStorable()
        assertEquals(0, service.callCount)
        assertTrue(plan.skips.isEmpty, plan.skips.toString())
        assertEquals(
            listOf(
                "Unreadable" to CreateRequest.SshKey(
                    privateKey = "not a key",
                    publicKey = "ssh-ed25519 AAAA comment",
                    fingerprint = "SHA256:abc",
                ),
                "Empty" to CreateRequest.SshKey(),
            ),
            plan.items.map { it.request.title to it.request.sshKey },
        )
        assertTrue(plan.items.all { it.request.type == DSecret.Type.SshKey })
        assertTrue(plan.items.all { it.request.fields.isEmpty() })
    }

    @Test
    fun `an incomplete ssh key is derived from its private key`() = runTest {
        // Vaultwarden drops an SSH key without its public key or fingerprint.
        val keyPair = fakeSshKeyPair()
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"type": 5, "name": "Private only", "sshKey": {"privateKey": "source key"}},
                  {"type": 5, "name": "Other public key", "sshKey": {"privateKey": "source key",
                    "publicKey": "ssh-ed25519 BBBB"}}
                ]}
            """.trimIndent(),
        )
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, plan.skips.toString())
        // The private key stays as written.
        val derived = CreateRequest.SshKey(
            privateKey = "source key",
            publicKey = keyPair.publicKey.ssh,
            fingerprint = keyPair.publicKey.fingerprint,
        )
        val byTitle = plan.items.associateBy { it.request.title }
        val privateOnly = byTitle.getValue("Private only").request
        assertEquals(DSecret.Type.SshKey, privateOnly.type)
        assertEquals(derived, privateOnly.sshKey)
        assertEquals(emptyList(), privateOnly.fields)

        // A public key that disagrees with the private one is kept as a field.
        val otherPublicKey = byTitle.getValue("Other public key").request
        assertEquals(DSecret.Type.SshKey, otherPublicKey.type)
        assertEquals(derived, otherPublicKey.sshKey)
        assertEquals(
            listOf(DSecret.Field("Public key", "ssh-ed25519 BBBB", type = DSecret.Field.Type.Text)),
            otherPublicKey.fields,
        )
    }

    @Test
    fun `a key without its fingerprint gets the one of its public key`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = buildJsonObject {
                put("encrypted", false)
                put(
                    "items",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("type", 5)
                                put("name", "Server")
                                put(
                                    "sshKey",
                                    buildJsonObject {
                                        put("privateKey", TEST_ED25519_PRIVATE_KEY)
                                        put("publicKey", TEST_ED25519_PUBLIC_KEY)
                                    },
                                )
                            },
                        )
                    },
                )
            }.toString(),
            sshKeyImportService = NativeSshKeyImportService,
        )
        plan.assertVaultStorable()
        assertTrue(plan.skips.isEmpty, plan.skips.toString())
        val request = plan.items.single().request
        assertEquals(DSecret.Type.SshKey, request.type)
        assertEquals(
            CreateRequest.SshKey(
                privateKey = TEST_ED25519_PRIVATE_KEY,
                publicKey = TEST_ED25519_PUBLIC_KEY,
                fingerprint = TEST_ED25519_FINGERPRINT,
            ),
            request.sshKey,
        )
        assertEquals(emptyList(), request.fields)
    }

    @Test
    fun `an incomplete ssh key that does not convert becomes a note`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [
                  {"type": 5, "name": "Unreadable", "sshKey": {"privateKey": "not a key",
                    "keyFingerprint": "SHA256:abc"}, "fields": [{"name": "Host", "value": "example.com", "type": 0}]}
                ]}
            """.trimIndent(),
            sshKeyImportService = FakeSshKeyImportService(
                result = SshKeyImportResult.Error(SshKeyImportError.UnsupportedFormat),
            ),
        )
        plan.assertVaultStorable()
        assertEquals(mapOf("Unreadable" to 1), plan.skips.titlesOf(ImportSkipReason.SshKey))
        val request = plan.items.single().request
        assertEquals(DSecret.Type.SecureNote, request.type)
        assertEquals(CreateRequest.SshKey(), request.sshKey)
        assertEquals(
            listOf(
                DSecret.Field("Private key", "not a key", type = DSecret.Field.Type.Hidden),
                DSecret.Field("Fingerprint", "SHA256:abc", type = DSecret.Field.Type.Text),
                DSecret.Field("Host", "example.com", type = DSecret.Field.Type.Text),
            ),
            request.fields,
        )
    }

    @Test
    fun `a file that is not json or nests too deep fails the import`() = runTest {
        assertEquals(
            ImportResult.Failure(ImportError.Parse),
            parseImport(ImportFormatId.Bitwarden, "name,url\n"),
        )
        assertEquals(
            ImportResult.Failure(ImportError.Parse),
            parseImport(ImportFormatId.Bitwarden, "[".repeat(10_000)),
        )
    }

    @Test
    fun `json without an items array is not an export`() = runTest {
        listOf(
            "{}",
            """{"folders":[]}""",
            """{"encrypted":false,"items":{}}""",
        ).forEach { text ->
            assertEquals(
                ImportResult.Failure(ImportError.Parse),
                parseImport(ImportFormatId.Bitwarden, text),
                text,
            )
        }
    }

    @Test
    fun `an export of an empty vault is empty not broken`() = runTest {
        val result = parseImport(ImportFormatId.Bitwarden, """{"encrypted":false,"folders":[],"items":[]}""")

        val plan = assertIs<ImportResult.Success>(result).plan
        assertTrue(plan.items.isEmpty())
        assertTrue(plan.folders.isEmpty())
    }

    @Test
    fun `a damaged passkey is counted and its login still imports`() = runTest {
        val plan = parseImportPlan(
            format = ImportFormatId.Bitwarden,
            text = """
                {"encrypted": false, "items": [{"type": 1, "name": "Site",
                  "login": {"username": "u", "fido2Credentials": [{"rpId": "site.test"}]}}]}
            """.trimIndent(),
        )
        val login = plan.items.single().request
        assertEquals("u", login.login.username)
        assertTrue(login.fido2Credentials.isEmpty())
        assertEquals(1, plan.skips[ImportSkipReason.Passkey])
        assertNull(login.login.totp)
    }
}

/**
 * A note called "Doc", encrypted with the password "hunter2" outside of the
 * app, by a script that also decrypts an export of the Bitwarden CLI.
 */
private val PROTECTED_EXPORT = buildJsonObject {
    put("encrypted", true)
    put("passwordProtected", true)
    put("salt", "c2FsdC1mb3ItdGVzdHM=")
    put("kdfType", 0)
    put("kdfIterations", 5_000)
    put(
        "encKeyValidation_DO_NOT_EDIT",
        "2.TJRIXgwhrmxBzh3+e2v6zg==|" +
            "M6UMbuQwCqirMTALeXlPCQ==|" +
            "f8kYhG0uvqDHnWjCwKU2FTFVDmacF3QCTmaUJVUua/8=",
    )
    put(
        "data",
        "2.GKw+c0PwFokMUQ6T+TUmEQ==|" +
            "7tsTvKvN0LRkw06edNQwzusJzKQAyMZwXjHag9JQRaJf8JsesoPeVlkDV4i3ARQvib/ACApBdqCKecRVX7dwcQ==|" +
            "vEkNR7wYMojdUEIJ7J3PT/87HzlsMrO0Cpk53KUv2v4=",
    )
}.toString()

/**
 * Written by hand for these tests.
 */
private val PLAIN_EXPORT = """
{
  "encrypted": false,
  "folders": [
    {"id": "f1", "name": "Work"},
    {"id": "f2", "name": "Work/Email"},
    {"id": "f3"}
  ],
  "items": [
    {
      "id": "i1", "folderId": "f2", "type": 1, "reprompt": 1, "name": "Mail", "favorite": true,
      "tags": ["work"],
      "fields": [
        {"name": "PIN", "value": "1234", "type": 1, "linkedId": null},
        {"name": "Flag", "value": "true", "type": 2, "linkedId": null},
        {"name": "Login", "value": null, "type": 3, "linkedId": 100},
        {"name": "Orphan", "value": null, "type": 3, "linkedId": 9999}
      ],
      "login": {
        "uris": [{"match": 1, "uri": "https://mail.test"}, {"match": null, "uri": "androidapp://com.mail"}, {"uri": " "}],
        "username": "alice", "password": "secret",
        "totp": "otpauth://totp/Mail?secret=JBSWY3DPEHPK3PXP",
        "fido2Credentials": [{
          "credentialId": "cred-id", "keyType": "public-key", "keyAlgorithm": "ECDSA", "keyCurve": "P-256",
          "keyValue": "key", "rpId": "mail.test", "rpName": "Mail", "counter": "3",
          "userHandle": "handle", "userName": "alice", "userDisplayName": "Alice",
          "discoverable": "true", "creationDate": "2024-01-01T00:00:00Z"
        }]
      },
      "passwordHistory": [
        {"lastUsedDate": "2024-01-01T00:00:00Z", "password": "old1"},
        {"lastUsedDate": "2024-01-02T00:00:00Z", "password": "old2"}
      ]
    },
    {"id": "i2", "folderId": "f1", "type": 2, "name": "Wi-Fi", "notes": "the password is 42", "secureNote": {"type": 0},
     "attachments": [{"id": "a1", "fileName": "router.png", "size": "100"}]},
    {"id": "i3", "type": 3, "name": "Visa", "card": {"cardholderName": "Alice", "number": "4111111111111111", "expMonth": "12", "expYear": "2030", "code": "123"}},
    {"id": "i4", "type": 4, "name": "Me", "identity": {"firstName": "Alice", "email": "alice@mail.test"}},
    {"id": "i5", "type": 5, "name": "Server", "sshKey": {"privateKey": "-----BEGIN OPENSSH PRIVATE KEY-----", "publicKey": "ssh-ed25519 AAAA", "keyFingerprint": "SHA256:abc"}},
    {"id": "i6", "type": 99, "name": "Future type"}
  ]
}
""".trimIndent()
