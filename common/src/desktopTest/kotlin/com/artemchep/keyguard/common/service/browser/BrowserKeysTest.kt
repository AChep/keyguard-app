package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.AddCliAgentUsageHistoryRequest
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_WINDOW_NEVER_ASK
import com.artemchep.keyguard.common.service.gpgagent.GpgAgentFields
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** The public keys of SSH and GPG key items, README `suggest_keys`, `fill_key`. */
class BrowserKeysTest {
    @Test
    fun `only visible keys of the kind with a public key are listed, favorites first, then by name`() =
        browserTest { scope ->
            val fixture = BrowserFixture(scope)
            fixture.profiles.value += createProfile("hidden", hidden = true)
            fixture.ciphers.value = listOf(
                sshKey("b", name = "beta").copy(customIcon = KeePassIcon.Console),
                sshKey("a", name = "Alpha", fingerprint = " "),
                sshKey("z", name = "Zulu", favorite = true, reprompt = true),
                sshKey("blank", publicKey = " "),
                sshKey("missing").copy(sshKey = DSecret.SshKey(privateKey = "private")),
                sshKey("deleted").copy(deletedDate = Instant.fromEpochSeconds(1)),
                sshKey("archived").copy(archivedDate = Instant.fromEpochSeconds(1)),
                sshKey("hidden", accountId = "hidden"),
                gpgKey("g").copy(customIcon = KeePassIcon.PaperLocked),
            )
            val client = paired(fixture)

            val ssh = client.call(suggestKeys(10, "ssh"))
            assertEquals(false, ssh.bool("blocked"))
            assertEquals(false, ssh.bool("truncated"))
            val items = ssh.items()
            assertEquals(listOf("Zulu", "Alpha", "beta"), items.map { it.string("name") })
            val (zulu, alpha, beta) = items
            assertEquals(true, zulu.bool("favorite"))
            assertEquals(true, zulu.bool("reprompt"))
            assertEquals("Work", zulu.string("account"))
            assertEquals(setOf("handle", "name", "account", "reprompt"), alpha.keys)
            assertEquals("SHA256:b", beta.string("fingerprint"))
            assertEquals("Console", beta.getValue("icon").jsonObject.string("predefined"))
            assertEquals(3, items.map { it.string("handle") }.toSet().size)

            val gpg = client.call(suggestKeys(11, "gpg")).items().single()
            assertEquals("Key g", gpg.string("name"))
            assertEquals("GPGFINGERPRINTg", gpg.string("fingerprint"))
            assertEquals("PaperLocked", gpg.getValue("icon").jsonObject.string("predefined"))
        }

    @Test
    fun `suggest_keys refuses another kind or an invalid page, and lists at most 50`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = (1..51).map { sshKey("$it", name = "Key ${it.toString().padStart(2, '0')}") }
        val client = paired(fixture)

        for (kind in listOf("rsa", "SSH", "")) {
            assertEquals("invalid_request", client.call(suggestKeys(10, kind)).string("error"), kind)
        }
        assertEquals("invalid_request", client.call(suggestKeys(11, "ssh", url = "file:///etc")).string("error"))
        val listed = client.call(suggestKeys(12, "ssh"))
        assertEquals(true, listed.bool("truncated"))
        assertEquals(50, listed.items().size)
        assertEquals("Key 01", listed.items().first().string("name"))
    }

    @Test
    fun `a blocked page lists no keys and refuses a fill`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(sshKey("a"))
        val client = paired(fixture)
        val handle = client.keyHandle(10, "ssh")

        fixture.urlBlocks.value = listOf(block("https://github.com"))
        val blocked = client.call(suggestKeys(11, "ssh"))
        assertEquals(true, blocked.bool("blocked"))
        assertTrue(blocked.items().isEmpty())
        assertEquals("not_allowed", client.call(fillKey(12, handle)).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `fill_key releases the public key once approved, and the window covers the key on the site`() =
        browserTest { scope ->
            val fixture = BrowserFixture(scope)
            fixture.ciphers.value = listOf(sshKey("a", name = "Work laptop"))
            val client = paired(fixture)
            val handle = client.keyHandle(10, "ssh")

            client.send(fillKey(11, handle))
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            val operation = assertIs<BrowserOperation.FillKey>(prompt.operation)
            assertEquals(BrowserKeyKind.SSH, operation.kind)
            assertEquals("https://github.com", operation.release.site)
            assertEquals("Work laptop", operation.release.name)
            assertEquals("SHA256:a", operation.release.username)
            assertEquals("Work", operation.release.accountName)
            assertEquals(true, operation.release.matched)
            assertNull(operation.release.topSite)
            assertNull(operation.release.addUri)
            assertEquals(1.hours, operation.release.approvalWindow)
            fixture.service.respondToApproval(prompt.id, approved = true)
            val response = checkNotNull(client.receive())
            assertEquals(setOf("id", "ok", "public_key", "name"), response.keys)
            assertEquals(sshPublicKey("a"), response.string("public_key"))
            assertEquals("Work laptop", response.string("name"))

            // Another page of the same site: no prompt.
            val again = client.call(fillKey(12, handle, url = "https://www.github.com/settings/keys"))
            assertEquals(sshPublicKey("a"), again.string("public_key"))
            assertTrue(fixture.service.approvals.value.isEmpty())

            // A key fill is recorded, but isn't a use of the item.
            val entries = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_FILL_KEY, count = 2)
            entries.forEach { entry ->
                assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, entry.response)
                assertEquals("a", entry.cipherId)
            }
            assertTrue(fixture.autofillHistory.isEmpty())
        }

    @Test
    fun `fill_key releases the armored block of a gpg key`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        fixture.ciphers.value = listOf(gpgKey("g"))
        val client = paired(fixture)
        val handle = client.keyHandle(10, "gpg")

        client.send(fillKey(11, handle))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val operation = assertIs<BrowserOperation.FillKey>(prompt.operation)
        assertEquals(BrowserKeyKind.GPG, operation.kind)
        assertEquals("GPGFINGERPRINTg", operation.release.username)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals(gpgPublicKey("g"), client.receive()?.string("public_key"))
    }

    @Test
    fun `a gpg key stored in the agent's fields is listed as the agents read it`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(
            createSecret(
                id = "legacy",
                name = "Legacy key",
                accountId = ACCOUNT_ID,
                type = DSecret.Type.GpgKey,
                fields = listOf(
                    agentField(GpgAgentFields.PUBLIC_KEY_ARMORED, gpgPublicKey("legacy")),
                    agentField(GpgAgentFields.FINGERPRINT, "LEGACYFINGERPRINT"),
                ),
            ),
        )
        val client = paired(fixture)

        val item = client.call(suggestKeys(10, "gpg")).items().single()
        assertEquals("Legacy key", item.string("name"))
        assertEquals("LEGACYFINGERPRINT", item.string("fingerprint"))
    }

    @Test
    fun `a key handle is bound to the site that issued it and only fill_key accepts it`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(sshKey("a"))
        fixture.login("l", uri = GITHUB)
        val client = paired(fixture)
        val handle = client.keyHandle(10, "ssh")

        assertEquals("not_allowed", client.call(fillKey(11, handle, url = "https://gitlab.com/")).string("error"))
        assertEquals("not_allowed", client.call(fillKey(12, handle, url = "http://github.com/")).string("error"))
        assertEquals("invalid_request", client.call(fillKey(13, "unknown")).string("error"))
        assertEquals("invalid_request", client.call(fillKey(14, handle, url = "github.com")).string("error"))
        val fill = """{"id":15,"type":"fill","handle":"$handle","url":"$GITHUB"}"""
        assertEquals("invalid_request", client.call(fill).string("error"))
        val login = client.call("""{"id":16,"type":"suggest","url":"$GITHUB"}""").items().single()
        val loginHandle = checkNotNull(login.string("handle"))
        assertEquals("invalid_request", client.call(fillKey(17, loginHandle)).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `a frame of another site always asks, even with never ask`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.ciphers.value = listOf(sshKey("a"))
        val client = paired(fixture)
        val handle = client.keyHandle(10, "ssh")
        assertEquals(sshPublicKey("a"), client.call(fillKey(11, handle)).string("public_key"))

        repeat(2) { index ->
            client.send(fillKey(12 + index, handle, topOrigin = "https://example.net"))
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            val release = assertIs<BrowserOperation.FillKey>(prompt.operation).release
            assertEquals("https://example.net", release.topSite)
            assertEquals(Duration.ZERO, release.approvalWindow)
            fixture.service.respondToApproval(prompt.id, approved = true)
            assertEquals(sshPublicKey("a"), client.receive()?.string("public_key"))
        }
        // A frame of the same site follows the approval window.
        val sameSite = client.call(fillKey(14, handle, topOrigin = "https://www.github.com"))
        assertEquals(sshPublicKey("a"), sameSite.string("public_key"))
    }

    @Test
    fun `a key that changes while the user is asked is not filled`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        val key = sshKey("a")
        val client = paired(fixture)
        val changes = listOf(
            "not_allowed" to key.copy(sshKey = key.sshKey?.copy(publicKey = sshPublicKey("other"))),
            "not_allowed" to key.copy(reprompt = true),
            "invalid_request" to key.copy(deletedDate = Instant.fromEpochSeconds(1)),
            "invalid_request" to key.copy(archivedDate = Instant.fromEpochSeconds(1)),
            "invalid_request" to key.copy(type = DSecret.Type.GpgKey),
        )
        var id = 10
        for ((error, changed) in changes) {
            fixture.ciphers.value = listOf(key)
            val handle = client.keyHandle(id++, "ssh")
            client.send(fillKey(id++, handle))
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            fixture.ciphers.value = listOf(changed)
            fixture.service.respondToApproval(prompt.id, approved = true)
            assertEquals(error, client.receive()?.string("error"), "$changed")
        }
        // A change of the name alone is still covered.
        fixture.ciphers.value = listOf(key)
        val handle = client.keyHandle(id++, "ssh")
        client.send(fillKey(id, handle))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.ciphers.value = listOf(key.copy(name = "Renamed"))
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("Renamed", client.receive()?.string("name"))
    }

    @Test
    fun `a key is not filled when the user denies it, or blocks the page or locks the vault while asked`() =
        browserTest { scope ->
            val fixture = BrowserFixture(scope, approvalWindow = Duration.ZERO)
            fixture.ciphers.value = listOf(sshKey("a"))
            val client = paired(fixture)
            val handle = client.keyHandle(10, "ssh")

            client.send(fillKey(11, handle))
            val denied = fixture.service.approvals.first { it.isNotEmpty() }.single()
            fixture.service.respondToApproval(denied.id, approved = false)
            assertEquals("user_denied", client.receive()?.string("error"))

            client.send(fillKey(12, handle))
            val blocked = fixture.service.approvals.first { it.isNotEmpty() }.single()
            fixture.urlBlocks.value = listOf(block("https://github.com"))
            fixture.service.respondToApproval(blocked.id, approved = true)
            assertEquals("not_allowed", client.receive()?.string("error"))
            fixture.urlBlocks.value = emptyList()

            client.send(fillKey(13, handle))
            val locked = fixture.service.approvals.first { it.isNotEmpty() }.single()
            // The session ends in place, so the prompt isn't denied first: the check after it refuses.
            fixture.retire()
            fixture.service.respondToApproval(locked.id, approved = true)
            assertEquals("vault_locked", client.receiveResponse(13).string("error"))
        }

    @Test
    fun `a key with re-prompt asks for the identity and a private window records nothing`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(sshKey("a", reprompt = true))
        val client = paired(fixture)
        val handle = client.keyHandle(10, "ssh")

        client.send(fillKey(11, handle, privateWindow = true))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertTrue(prompt.requiresIdentity)
        assertTrue(fixture.service.confirmIdentity(prompt.id) { true })
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals(sshPublicKey("a"), client.receive()?.string("public_key"))
        delay(100)
        assertTrue(fixture.recorded().none { it.request == CliAgentUsageHistoryRequestType.BROWSER_FILL_KEY })
    }
}

private const val GITHUB = "https://github.com/settings/ssh/new"

private fun sshPublicKey(id: String) = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA$id user@$id"

private fun gpgPublicKey(id: String) =
    """
        -----BEGIN PGP PUBLIC KEY BLOCK-----

        mDMEZ$id
        -----END PGP PUBLIC KEY BLOCK-----
    """.trimIndent() + "\n"

@Suppress("LongParameterList")
private fun sshKey(
    id: String,
    name: String = "Key $id",
    publicKey: String = sshPublicKey(id),
    fingerprint: String = "SHA256:$id",
    favorite: Boolean = false,
    reprompt: Boolean = false,
    accountId: String = ACCOUNT_ID,
) = createSecret(
    id = id,
    name = name,
    accountId = accountId,
    type = DSecret.Type.SshKey,
    favorite = favorite,
    reprompt = reprompt,
    sshKey = DSecret.SshKey(privateKey = "private-$id", publicKey = publicKey, fingerprint = fingerprint),
)

private fun gpgKey(id: String) = createSecret(
    id = id,
    name = "Key $id",
    accountId = ACCOUNT_ID,
    type = DSecret.Type.GpgKey,
    gpgKey = DSecret.GpgKey(publicKeyArmored = gpgPublicKey(id), fingerprint = "GPGFINGERPRINT$id"),
)

private fun agentField(name: String, value: String) = DSecret.Field(name, value, type = DSecret.Field.Type.Text)

private fun block(uri: String) = DGlobalUrlBlock(
    name = "Blocked",
    description = "",
    uri = uri,
    mode = MatchDetection.Host,
    createdDate = Instant.fromEpochSeconds(0),
    enabled = true,
    exposed = false,
)

private fun suggestKeys(id: Int, kind: String, url: String = GITHUB) =
    """{"id":$id,"type":"suggest_keys","url":"$url","kind":"$kind","include_icons":true}"""

private fun fillKey(
    id: Int,
    handle: String,
    url: String = GITHUB,
    topOrigin: String? = null,
    privateWindow: Boolean = false,
): String {
    val top = topOrigin?.let { ""","top_origin":"$it"""" }.orEmpty()
    val private = if (privateWindow) ""","private_window":true""" else ""
    return """{"id":$id,"type":"fill_key","handle":"$handle","url":"$url"$top$private}"""
}

private suspend fun BrowserClient.keyHandle(id: Int, kind: String): String =
    checkNotNull(call(suggestKeys(id, kind)).items().single().string("handle"))

private fun JsonObject.items(): List<JsonObject> = (getValue("items") as JsonArray).map { it.jsonObject }

private suspend fun BrowserFixture.awaitRecorded(
    type: CliAgentUsageHistoryRequestType,
    count: Int,
): List<AddCliAgentUsageHistoryRequest> = withTimeout(TIMEOUT) {
    var recorded = recorded().filter { it.request == type }
    while (recorded.size < count) {
        delay(10)
        recorded = recorded().filter { it.request == type }
    }
    recorded
}
