package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_WINDOW_NEVER_ASK
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityField
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityMode
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class BrowserIdentitiesTest {
    @Test
    fun `only eligible identities with requested details count towards pagination`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.folders.value = listOf(
            DFolder(
                id = "family",
                accountId = ACCOUNT_ID,
                revisionDate = Instant.fromEpochSeconds(0),
                service = BitwardenService(),
                deleted = false,
                synced = true,
                name = "Family",
            ),
        )
        fixture.profiles.value += createProfile("hidden", hidden = true)
        fixture.collections.value = listOf(hiddenCollection)
        val favorite = home.copy(favorite = true, folderId = "family")
        fixture.ciphers.value = listOf(
            home.copy(id = "hidden", accountId = "hidden"),
            home.copy(id = "collection", collectionIds = setOf("restricted")),
            home.copy(id = "deleted", deletedDate = home.revisionDate),
            home.copy(id = "archived", archivedDate = home.revisionDate),
            home.copy(id = "login", type = DSecret.Type.Login),
            home.copy(id = "empty", identity = DSecret.Identity(firstName = " ", phone = "123")),
        ) + List(50) { home.copy(id = "other-$it", name = "Other $it") } + favorite
        val client = paired(fixture)
        val response = client.call(suggest())
        val items = response.suggestions()
        assertEquals(50, items.size)
        assertEquals(true, response.bool("truncated"))
        val first = items.first()
        assertEquals(setOf("handle", "title", "available"), first.keys)
        assertEquals("Home", first.string("title"))
        assertEquals(
            listOf("name", "street-address", "postal-code"),
            first.getValue("available").jsonArray.map {
                it.jsonPrimitive.content
            },
        )
        val detailed = client.call(suggest("""$TARGET,"include_details":true""")).suggestions().first()
        assertEquals("Family", detailed.getValue("details").jsonObject.string("folder"))
        val next = client.call(suggest("""$TARGET,"offset":50,"include_details":true"""))
        assertEquals(false, next.bool("truncated"))
        val last = next.suggestions().single()
        assertEquals("Other 49", last.string("title"))
        assertEquals(setOf("account"), last.getValue("details").jsonObject.keys)
    }

    @Test
    fun `an identity never releases an unrequested field or reuses an approval`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        val handle = client.identityHandle()
        repeat(2) {
            client.send(fill(handle))
            val prompt = fixture.prompt()
            val operation = assertIs<BrowserOperation.FillIdentity>(prompt.operation)
            assertEquals("https://shop.example", operation.release.site)
            assertEquals("Home", operation.release.name)
            assertNull(operation.release.username)
            assertEquals(Duration.ZERO, operation.release.approvalWindow)
            assertEquals(BrowserIdentityMode.SHIPPING, operation.mode)
            assertEquals(
                listOf(
                    BrowserIdentityField.NAME,
                    BrowserIdentityField.STREET_ADDRESS,
                    BrowserIdentityField.POSTAL_CODE,
                ),
                operation.fields,
            )
            fixture.service.respondToApproval(prompt.id, approved = true)
            val reply = client.receiveResponse(11)
            assertEquals(setOf("id", "ok", "values"), reply.keys)
            val values = reply.getValue("values").jsonObject
            assertEquals(setOf("name", "street-address", "postal-code"), values.keys)
            assertEquals("Alex Example", values.string("name"))
            assertEquals("Main Street\nUnit 3", values.string("street-address"))
            assertEquals("01234", values.string("postal-code"))
        }
        withTimeout(TIMEOUT) {
            while (fixture.recorded().count { it.request == historyType } < 2) delay(10)
        }
        assertTrue(
            fixture.recorded().filter { it.request == historyType }.all {
                it.cipherId == home.id && it.response == CliAgentUsageHistoryResponseType.SUCCESS
            },
        )
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `private fills return individual contact and address fields without filling gaps`() = browserTest { scope ->
        // Run the fixture's in-memory recorder inline before checking for absence.
        val fixture = BrowserFixture(scope + Dispatchers.Unconfined)
        fixture.ciphers.value = listOf(home.copy(identity = person.copy(country = "Canada")))
        val client = paired(fixture)
        val page = """"origin":"https://shop.example","private_window":true,"fields":"""
        val handle = client.identityHandle(
            page + """["email","tel","address-line1","address-line2","address-line3","country-name"]""",
        )
        val target = page + """["tel","email","address-line1","address-line2","address-line3","country-name"]"""
        client.send(fill(handle, target))
        val prompt = fixture.prompt()
        assertNull(assertIs<BrowserOperation.FillIdentity>(prompt.operation).mode)
        fixture.service.respondToApproval(prompt.id, approved = true)
        val values = client.receiveResponse(11).getValue("values").jsonObject
        assertEquals(
            mapOf(
                "email" to "private@example.com",
                "tel" to "123",
                "address-line1" to "Main Street",
                "address-line3" to "Unit 3",
                "country-name" to "Canada",
            ),
            values.mapValues { it.value.jsonPrimitive.content },
        )
        assertTrue(fixture.recorded().none { it.request == historyType })
    }

    @Test
    fun `the target must match the handle including origin mode privacy and field set`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        assertEquals("not_allowed", client.call(suggest(TARGET.replace("https:", "http:"))).string("error"))
        val handle = client.identityHandle()
        for (change in listOf(
            TARGET.replace("shop.", "other."),
            TARGET.replace("shipping", "billing"),
            TARGET.replace("name", "email"),
            TARGET.replace("]", ""","tel"]"""),
            """$TARGET,"private_window":true""",
        )) {
            assertEquals("not_allowed", client.call(fill(handle, change)).string("error"))
        }
        assertEquals("invalid_request", client.call(fill("invalid")).string("error"))
        for (bad in listOf(
            TARGET.replace("shipping", "unrecognized"),
            TARGET.replace("name", "ssn"),
            TARGET.replace("name", "username"),
            TARGET.replace("name", "postal-code"),
            TARGET.substringBefore('[') + "[]",
            TARGET.replace("shop.example", "shop.example/path"),
            """$TARGET,"offset":-1""",
        )) {
            assertEquals("invalid_request", client.call(suggest(bad)).string("error"), bad)
        }
        fixture.ciphers.value = listOf(home.copy(revisionDate = home.revisionDate + 1.seconds))
        assertEquals("not_allowed", client.call(fill(handle)).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `host blocks respect explicit ports and match all ports when omitted`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        val shop = "https://shop.example"
        val port = TARGET.replace(shop, "$shop:8443")
        val block = DGlobalUrlBlock(
            name = "Shop",
            description = "",
            uri = "$shop:8443",
            mode = MatchDetection.Host,
            createdDate = Instant.fromEpochSeconds(0),
            enabled = true,
            exposed = false,
        )
        fixture.urlBlocks.value = listOf(block)
        assertEquals("not_allowed", client.call(suggest(port)).string("error"))
        assertEquals("Home", client.call(suggest()).suggestions().single().string("title"))
        val other = TARGET.replace(shop, "$shop:9443")
        assertEquals("Home", client.call(suggest(other)).suggestions().single().string("title"))
        fixture.urlBlocks.value = listOf(block.copy(uri = shop))
        assertEquals("not_allowed", client.call(suggest(other)).string("error"))
    }

    @Test
    fun `exact blocks include the port before and after approval`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        val origin = "https://shop.example:8443"
        val page = TARGET.replace("https://shop.example", origin)
        val request = fill(client.identityHandle(page), page)
        client.send(request)
        val prompt = fixture.prompt()
        val block = DGlobalUrlBlock(
            name = "Shop",
            description = "",
            uri = origin,
            mode = MatchDetection.Exact,
            createdDate = Instant.fromEpochSeconds(0),
            enabled = true,
            exposed = false,
        )
        fixture.urlBlocks.value = listOf(block)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("not_allowed", client.receiveResponse(11).string("error"))
        assertEquals("not_allowed", client.call(suggest(page)).string("error"))
        assertEquals("not_allowed", client.call(request).string("error"))
        assertEquals("Home", client.call(suggest()).suggestions().single().string("title"))
        fixture.urlBlocks.value = listOf(block.copy(uri = "https://shop.example"))
        assertEquals("not_allowed", client.call(suggest(page)).string("error"))
    }

    @Test
    fun `a refused stale identity records the site without any values`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        val request = fill(client.identityHandle())
        fixture.ciphers.value = emptyList()
        assertEquals("not_allowed", client.call(request).string("error"))
        val recorded = withTimeout(TIMEOUT) {
            while (fixture.recorded().none { it.request == historyType }) delay(10)
            fixture.recorded().single { it.request == historyType }
        }
        assertEquals("https://shop.example", recorded.browserDetails.pageOrigin)
        assertNull(recorded.cipherId)
    }

    @Test
    fun `rechecks item data and collection permission while approval is open`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = home.copy(collectionIds = setOf("restricted"))
        fixture.ciphers.value = listOf(item)
        val client = paired(fixture)
        val request = fill(client.identityHandle())
        client.send(request)
        val first = fixture.prompt()
        fixture.ciphers.value = listOf(item.copy(identity = person.copy(firstName = "Other")))
        fixture.service.respondToApproval(first.id, approved = true)
        assertEquals("not_allowed", client.receiveResponse(11).string("error"))
        fixture.ciphers.value = listOf(item)
        client.send(request)
        val next = fixture.prompt()
        fixture.collections.value = listOf(hiddenCollection)
        fixture.service.respondToApproval(next.id, approved = true)
        assertEquals("not_allowed", client.receiveResponse(11).string("error"))
    }

    @Test
    fun `private fills require reprompt and recheck blocks without logging`() = browserTest { scope ->
        // Run the fixture's in-memory recorder inline before checking for absence.
        val fixture = BrowserFixture(scope + Dispatchers.Unconfined)
        fixture.ciphers.value = listOf(home.copy(reprompt = true))
        val client = paired(fixture)
        val page = """$TARGET,"private_window":true"""
        val request = fill(client.identityHandle(page), page)
        client.send(request)
        val denied = fixture.prompt()
        assertTrue(denied.requiresIdentity)
        fixture.service.respondToApproval(denied.id, approved = true)
        assertEquals("user_denied", client.receiveResponse(11).string("error"))
        client.send(request)
        val prompt = fixture.prompt()
        assertTrue(fixture.service.confirmIdentity(prompt.id) { true })
        fixture.urlBlocks.value = listOf(
            DGlobalUrlBlock(
                name = "Shop",
                description = "",
                uri = "https://shop.example",
                mode = MatchDetection.Host,
                createdDate = Instant.fromEpochSeconds(0),
                enabled = true,
                exposed = false,
            ),
        )
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("not_allowed", client.receiveResponse(11).string("error"))
        assertEquals("not_allowed", client.call(suggest(page)).string("error"))
        assertTrue(fixture.recorded().none { it.request == historyType })
    }

    @Test
    fun `a queued identity reply cannot outlive the vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        val sent = CompletableDeferred<Unit>()
        client.pipe.sentGate = sent
        try {
            val handle = client.identityHandle()
            client.send(fill(handle))
            val prompt = fixture.prompt()
            val checked = CompletableDeferred<Unit>()
            fixture.beforeCollectionsRead = { checked.complete(Unit) }
            fixture.service.respondToApproval(prompt.id, approved = true)
            withTimeout(TIMEOUT) { checked.await() }
            // The approved reply queues behind the suggestion's write.
            delay(250)
            fixture.retire()
        } finally {
            sent.complete(Unit)
        }
        val reply = client.receiveResponse(11)
        assertEquals("vault_locked", reply.string("error"))
        assertNull(reply["values"])
    }

    @Test
    fun `retiring the vault during approval stops the fill`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(home)
        val client = paired(fixture)
        client.send(fill(client.identityHandle()))
        val prompt = fixture.prompt()
        fixture.retire()
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("vault_locked", client.receiveResponse(11).string("error"))
    }
}

private val person = DSecret.Identity(
    firstName = "Alex",
    middleName = " \uFEFF ",
    lastName = "Example",
    address1 = "Main Street",
    address2 = "\uFEFF",
    address3 = "Unit 3",
    postalCode = "01234",
    email = "private@example.com",
    phone = "123",
    username = "private",
    ssn = "secret",
    licenseNumber = "secret",
    passportNumber = "secret",
)

private val home = createSecret(
    id = "home",
    name = "Home",
    accountId = ACCOUNT_ID,
    type = DSecret.Type.Identity,
    identity = person,
)

private val hiddenCollection = DCollection(
    id = "restricted",
    externalId = null,
    organizationId = null,
    accountId = ACCOUNT_ID,
    revisionDate = Instant.fromEpochSeconds(0),
    name = "Hidden",
    readOnly = false,
    hidePasswords = true,
)

private val historyType = CliAgentUsageHistoryRequestType.BROWSER_FILL_IDENTITY
private const val TARGET = """"origin":"https://shop.example","mode":"shipping",""" +
    """"fields":["name","street-address","address-line2","postal-code"]"""

private fun suggest(page: String = TARGET) = """{"id":10,"type":"suggest_identities",$page}"""

private fun fill(
    handle: String,
    page: String = TARGET,
) = """{"id":11,"type":"fill_identity","handle":"$handle",$page}"""

private fun JsonObject.suggestions() = getValue("items").jsonArray.map { it.jsonObject }

private suspend fun BrowserFixture.prompt() = service.approvals.first { it.isNotEmpty() }.single()

private suspend fun BrowserClient.identityHandle(page: String = TARGET) =
    checkNotNull(call(suggest(page)).suggestions().single().string("handle"))
