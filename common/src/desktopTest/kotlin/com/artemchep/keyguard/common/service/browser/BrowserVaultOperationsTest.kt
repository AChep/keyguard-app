@file:Suppress("TooManyFunctions") // The requests and the checks of the responses.

package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.AddCipherOpenedHistoryRequest
import com.artemchep.keyguard.common.model.AddCipherUsedPasskeyHistoryRequest
import com.artemchep.keyguard.common.model.AddCliAgentUsageHistoryRequest
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryClient
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DEquivalentDomains
import com.artemchep.keyguard.common.model.DFolder
import com.artemchep.keyguard.common.model.DGeneratorEmailRelay
import com.artemchep.keyguard.common.model.DGlobalUrlBlock
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.PasswordGeneratorConfig
import com.artemchep.keyguard.common.model.UrlBlockScope
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.agent.AGENT_APPROVAL_WINDOW_NEVER_ASK
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.tld.impl.TldServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserVaultState
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.util.io.toSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource
import kotlin.uuid.Uuid
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.io.Source
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The requests of a paired extension that reach the vault, README section 5. */
@Suppress("LargeClass", "TooManyFunctions")
class BrowserVaultOperationsTest {
    @Test
    fun `queued login and code releases cannot outlive the vault`() = browserTest { scope ->
        for (type in listOf("fill", "totp", "totp_step")) {
            val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
            fixture.login("a", totp = TOTP)
            val client = paired(fixture)
            val handle = client.handle(10, PAGE)
            val request = """{"id":11,"type":"$type","handle":"$handle","url":"$PAGE"}"""
            val reply = fixture.queuedRelease(client, request, approve = null)
            assertEquals("vault_locked", reply.string("error"), type)
        }
    }

    @Test
    fun `a replacement vault does not mask a denied release`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val reply = fixture.queuedRelease(client, fill(11, client.handle(10, PAGE), PAGE), approve = false)
        assertEquals("user_denied", reply.string("error"))
    }

    @Test
    fun `a queued card cannot outlive the vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.login("a").copy(type = DSecret.Type.Card, login = null, card = activeCard)
        fixture.ciphers.value = listOf(item)
        val client = paired(fixture)
        val page = """"origin":"https://shop.example","targets":{"number":"https://shop.example"}"""
        val handle = client.call("""{"id":10,"type":"suggest_cards",$page}""").items().single().string("handle")
        val reply = fixture.queuedRelease(client, """{"id":11,"type":"fill_card","handle":"$handle",$page}""")
        assertEquals("vault_locked", reply.string("error"))
    }

    @Test
    fun `icons are opt in and save preview requires one eligible login`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGMQDJ35HwADeQH/CRbg0gAAAABJRU5ErkJggg=="
        val login = fixture.login("a").copy(customIcon = KeePassIcon.World, iconImage = EntryImage(png))
        fixture.ciphers.value = listOf(login)
        val client = paired(fixture)
        assertNull(client.call(suggest(10, PAGE)).items().single()["icon"])
        val request = """{"id":11,"type":"suggest","url":"$PAGE","include_icons":true}"""
        val icon = client.call(request).items().single().getValue("icon").jsonObject
        assertEquals("World", icon.string("predefined"))
        assertEquals(png, icon.string("png"))

        fun preview(id: Int) = """{"id":$id,"type":"save_preview","url":"$PAGE","username":"alice"}"""
        assertEquals(icon, client.call(preview(12))["icon"])
        val search = """{"id":13,"type":"search","url":"$PAGE","query":"alice","include_icons":true}"""
        val links = """{"id":14,"type":"list_links","query":"alice","include_icons":true}"""
        for (call in listOf(search, links)) {
            assertEquals(icon, client.call(call).items().single()["icon"])
        }
        fixture.login("b")
        assertNull(client.call(preview(15))["icon"])
        fixture.ciphers.value = listOf(login.copy(reprompt = true))
        assertNull(client.call(preview(16))["icon"])
        fixture.ciphers.value = listOf(login)
        fixture.urlBlocks.value = listOf(urlBlock(UrlBlockScope.SAVE))
        assertNull(client.call(preview(17))["icon"])
        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(preview(18)).string("error"))
    }

    @Test
    fun `a listing cannot return icons from a retired vault`() = browserTest { scope ->
        for (type in listOf("suggest", "search")) {
            val fixture = BrowserFixture(scope)
            fixture.ciphers.value = listOf(fixture.login("a").copy(customIcon = KeePassIcon.World))
            val client = paired(fixture)
            fixture.beforeCollectionsRead = fixture::retire
            val request = """{"id":10,"type":"$type","url":"$PAGE","query":"alice","include_icons":true}"""
            val response = client.callSkippingEvents(request)
            assertEquals("vault_locked", response.string("error"), type)
            assertNull(response["items"])
        }
    }

    @Test
    fun `only valid portable icons are offered and the predefined choice survives invalid previews`() {
        val login = createSecret("a").copy(customIcon = KeePassIcon.Key)
        val reference = EntryImage.fromKeePass("account", Uuid.random())
        for (image in listOf(reference, EntryImage(""), EntryImage("YQ=="), EntryImage("A".repeat(3000)))) {
            val item = login.copy(iconImage = image)
            assertNull(item.browserIcon(true))
            val custom = item.copy(customIcon = KeePassIcon.World)
            assertNull(custom.browserIcon(false))
            val icon = checkNotNull(custom.browserIcon(true))
            assertEquals("World", icon.predefined)
            assertNull(icon.png)
        }
    }

    @Test
    fun `save preview requires an editable URI match and a username`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val login = fixture.login("a").copy(name = "Example", customIcon = KeePassIcon.World)
        fixture.ciphers.value = listOf(login)
        val client = paired(fixture)
        fun preview(id: Int, url: String = PAGE, username: String = "alice") =
            """{"id":$id,"type":"save_preview","url":"$url","username":"$username"}"""
        assertEquals("invalid_request", client.call(preview(10, url = "invalid")).string("error"))
        assertNull(client.call(preview(11, username = ""))["icon"])
        fixture.canWrite.value = false
        assertNull(client.call(preview(12))["icon"])
        fixture.canWrite.value = true
        fixture.ciphers.value = listOf(login.copy(uris = emptyList()))
        assertNull(client.call(preview(13))["icon"])
    }

    private val activeCard = DSecret.Card(number = "4242424242424242", expMonth = "12", expYear = "2099")

    @Test
    fun `card expiry is inclusive and requires a valid month and year`() {
        val today = LocalDate(2026, 12, 31)
        fun eligible(month: String?, year: String?) =
            activeCard.copy(expMonth = month, expYear = year).isActiveForAutofill(today)

        assertTrue(eligible("12", "2026"))
        assertTrue(eligible(" 12 ", " 26 "))
        assertTrue(eligible("1", "27"))
        assertFalse(eligible("11", "26"))
        assertFalse(activeCard.copy(expYear = "2026").isActiveForAutofill(LocalDate(2027, 1, 1)))
        for (month in listOf(null, "", "00", "13", "001", "+1", "Jan")) {
            assertFalse(eligible(month, "2027"))
        }
        for (year in listOf(null, "", "7", "027", "+027", "20270", "20xx")) {
            assertFalse(eligible("01", year))
        }
    }

    @Test
    fun `a card with a start date is eligible from the first day of that month`() {
        val card = activeCard.copy(fromMonth = "02", fromYear = "27")
        assertFalse(card.isActiveForAutofill(LocalDate(2027, 1, 31)))
        assertTrue(card.isActiveForAutofill(LocalDate(2027, 2, 1)))
        assertFalse(card.copy(fromYear = null).isActiveForAutofill(LocalDate(2027, 2, 1)))
    }

    @Test
    fun `only active cards are paged and a stale selection cannot fill an expired card`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.login("a").copy(
            type = DSecret.Type.Card,
            login = null,
            card = activeCard,
            customIcon = KeePassIcon.Money,
        )
        val expired = activeCard.copy(expYear = "2000")
        fixture.ciphers.value = listOf(
            item.copy(id = "expired", name = "Expired", favorite = true, card = expired),
            item.copy(id = "future", card = activeCard.copy(fromMonth = "01", fromYear = "2099")),
            item.copy(id = "incomplete", card = activeCard.copy(expMonth = null)),
            item,
        )
        val client = paired(fixture)
        val page = """"origin":"https://shop.example","targets":{"number":"https://shop.example"}"""
        val cards = """{"id":10,"type":"suggest_cards",$page,"include_icons":true}"""
        val inline = client.call(cards).items().single()
        assertEquals("Money", inline.getValue("icon").jsonObject.string("predefined"))
        assertNull(inline["details"])
        val popup = client.call("""{"id":11,"type":"suggest_cards",$page,"include_details":true}""").items()
        assertEquals(item.name, popup.single().getValue("details").jsonObject.string("title"))
        assertTrue(client.call("""{"id":12,"type":"suggest_cards",$page,"offset":1}""").items().isEmpty())
        fixture.ciphers.value = listOf(item.copy(card = expired))
        val handle = checkNotNull(inline.string("handle"))
        val fill = """{"id":13,"type":"fill_card",$page,"handle":"$handle"}"""
        assertEquals("not_allowed", client.call(fill).string("error"))
    }

    @Test
    fun `cards bind masked suggestions to their destinations and always ask before release`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        val item = fixture.login("a").copy(
            type = DSecret.Type.Card,
            login = null,
            card = activeCard.copy(number = "4242 4242 4242 4242", code = "012", cardholderName = "Test"),
        )
        fixture.ciphers.value = listOf(item)
        val client = paired(fixture)
        val targets = """{"number":"https://pay.example","code":"https://pay.example"}"""
        val page = """"origin":"https://shop.example","targets":$targets"""
        val list = """{"id":10,"type":"suggest_cards",$page}"""
        assertEquals("not_allowed", client.call(list.replace("https:", "http:")).string("error"))
        val suggestion = client.call(list).items().single()
        assertEquals("4242", suggestion.string("last4"))
        assertTrue(suggestion.keys.all { it in setOf("last4", "brand", "handle") })
        val handle = checkNotNull(suggestion.string("handle"))
        val request = """{"id":11,"type":"fill_card","handle":"$handle",$page}"""
        assertEquals("not_allowed", client.call(request.replace("pay.", "other.")).string("error"))
        assertEquals("invalid_request", client.call(fill(12, handle, PAGE)).string("error"))
        client.send(request)
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val operation = assertIs<BrowserOperation.FillCard>(prompt.operation)
        assertEquals("https://pay.example", operation.targets.code)
        assertEquals(Duration.ZERO, operation.release.approvalWindow)
        assertTrue(operation.release.matched)
        fixture.service.respondToApproval(prompt.id, approved = true)
        val response = checkNotNull(client.receive())
        assertEquals("4242424242424242", response.string("number"))
        assertEquals("012", response.string("code"))
        assertNull(response["name"])
        client.send(request)
        val next = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.ciphers.value = emptyList()
        fixture.service.respondToApproval(next.id, approved = true)
        assertEquals("not_allowed", client.receive()?.string("error"))
    }

    @Test
    fun `a card is not filled once the vault locks while the user is asked`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.ciphers.value = listOf(
            fixture.login("a").copy(type = DSecret.Type.Card, login = null, card = activeCard),
        )
        val client = paired(fixture)
        val page = """"origin":"https://shop.example","targets":{"number":"https://shop.example"}"""
        val handle = client.call("""{"id":10,"type":"suggest_cards",$page}""").items().single().string("handle")
        client.send("""{"id":11,"type":"fill_card",$page,"handle":"$handle"}""")
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        // The session ends in place, so the prompt isn't denied first: the check after it refuses.
        fixture.retire()
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("vault_locked", client.receiveResponse(11).string("error"))
    }

    @Test
    fun `only the popup requests card item labels and no payment values accompany them`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.folders.value = listOf(folder("f", "Banking"), folder("f", "Other", "other"))
        val card = fixture.login("a", name = "Travel").copy(
            type = DSecret.Type.Card,
            login = null,
            folderId = "f",
            revisionDate = Instant.parse("2026-01-02T03:04:05Z"),
            card = activeCard.copy(cardholderName = "Test", code = "123"),
        )
        fixture.ciphers.value = listOf(card, card.copy(id = "b", name = "Work card", favorite = true))
        val client = paired(fixture)
        val page = """"origin":"https://shop.example","targets":{"number":"https://shop.example"}"""
        val inline = client.call("""{"id":10,"type":"suggest_cards",$page}""").items()
        assertTrue(inline.all { "details" !in it })
        val popup = client.call("""{"id":11,"type":"suggest_cards",$page,"include_details":true}""").items()
        assertEquals("Work card", popup.first().getValue("details").jsonObject.string("title"))
        val item = popup.last()
        assertTrue(item.keys.all { it in setOf("handle", "last4", "brand", "details") })
        val details = item.getValue("details").jsonObject
        assertEquals(setOf("title", "account", "folder", "revision_date"), details.keys)
        assertEquals("Travel", details.string("title"))
        assertEquals("Work", details.string("account"))
        assertEquals("Banking", details.string("folder"))
        assertEquals("2026-01-02T03:04:05Z", details.string("revision_date"))
    }

    @Test
    fun `payment card approval checks identity and blocked providers even in private windows`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.login("a", reprompt = true).copy(
            type = DSecret.Type.Card,
            login = null,
            card = activeCard.copy(code = "123"),
        )
        fixture.ciphers.value = listOf(item, item.copy(id = "b", archivedDate = Instant.fromEpochSeconds(1)))
        val client = paired(fixture)
        val targets = """{"number":"https://pay.example"}"""
        val page = """"origin":"https://shop.example","targets":$targets,"private_window":true"""
        val list = """{"id":10,"type":"suggest_cards",$page}"""
        val handle = client.call(list).items().single().string("handle")
        val request = """{"id":11,"type":"fill_card","handle":"$handle",$page}"""
        client.send(request)
        val denied = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertTrue(denied.requiresIdentity)
        fixture.service.respondToApproval(denied.id, approved = true)
        assertEquals("user_denied", client.receive()?.string("error"))
        client.send(request)
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.urlBlocks.value = listOf(
            DGlobalUrlBlock(
                name = "Provider",
                description = "",
                uri = "https://pay.example",
                mode = MatchDetection.Host,
                createdDate = Instant.fromEpochSeconds(0),
                enabled = true,
                exposed = false,
            ),
        )
        assertTrue(fixture.service.confirmIdentity(prompt.id) { true })
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("not_allowed", client.receive()?.string("error"))
        assertEquals("not_allowed", client.call(list).string("error"))
        assertTrue(fixture.recorded().none { it.request == CliAgentUsageHistoryRequestType.BROWSER_FILL_CARD })
    }

    private fun paymentDomains() = TldServiceImpl(
        textService = object : TextService {
            override suspend fun readFromResources(fileResource: FileResource): Source {
                require(fileResource == FileResource.publicSuffixList)
                return "uk\nco.uk".toSource()
            }

            override fun readFromFile(uri: String): Source = error("Not used in this test.")
        },
        logRepository = LogRepositoryBridge(emptyList()),
    )

    @Test
    fun `hosted cards bind merchant expiry and provider subdomains to one approval`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, tldService = paymentDomains())
        fixture.ciphers.value = listOf(
            fixture.login("a").copy(
                type = DSecret.Type.Card,
                login = null,
                card = activeCard.copy(code = "012"),
            ),
        )
        val client = paired(fixture)
        val shop = "https://shop.example"
        val number = "https://pan.provider.co.uk"
        val code = "https://cvv.provider.co.uk"
        val targets = """{"number":"$number","code":"$code","month":"$shop","year":"$shop"}"""
        val page = """"origin":"$shop","targets":$targets"""
        val list = """{"id":10,"type":"suggest_cards",$page}"""
        for (other in listOf(shop, "https://other.co.uk", "$code:8443", "http://cvv.provider.co.uk")) {
            assertEquals("not_allowed", client.call(list.replace(code, other)).string("error"))
        }
        val mixed = list.replace(""""year":"$shop""", """"year":"$number""")
        assertEquals("not_allowed", client.call(mixed).string("error"))
        val handle = client.call(list).items().single().string("handle")
        val request = """{"id":11,"type":"fill_card","handle":"$handle",$page}"""
        assertEquals("not_allowed", client.call(request.replace(code, number)).string("error"))
        client.send(request)
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val recipients = assertIs<BrowserOperation.FillCard>(prompt.operation).targets
        assertEquals(code, recipients.code)
        assertEquals(shop, recipients.month)
        assertEquals(number, recipients.number)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("012", client.receive()?.string("code"))
        client.send(request)
        val next = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.urlBlocks.value = listOf(
            DGlobalUrlBlock(
                name = "CVV host",
                description = "",
                uri = code,
                mode = MatchDetection.Host,
                createdDate = Instant.fromEpochSeconds(0),
                enabled = true,
                exposed = false,
            ),
        )
        fixture.service.respondToApproval(next.id, approved = true)
        assertEquals("not_allowed", client.receive()?.string("error"))
        assertEquals("not_allowed", client.call(list).string("error"))
    }

    @Test
    fun `vault favorites come first in normal and private windows and still require approval`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val card = fixture.login("a").copy(
            type = DSecret.Type.Card,
            login = null,
            card = activeCard.copy(brand = "Visa"),
        )
        fixture.ciphers.value = listOf(
            card.copy(id = "b", favorite = false, card = activeCard.copy(number = "5555555555554444")),
            card.copy(favorite = true),
        )
        val client = paired(fixture)
        val origin = "https://shop.example"
        val page = """"origin":"$origin","targets":{"number":"$origin","brand":"$origin"}"""
        val list = """{"id":10,"type":"suggest_cards",$page}"""
        val items = client.call(list).items()
        val expected = listOf("4242", "4444")
        assertEquals(expected, items.map { it.string("last4") })
        val privateItems = client.call("""{"id":11,"type":"suggest_cards",$page,"private_window":true}""").items()
        assertEquals(expected, privateItems.map { it.string("last4") })
        val handle = checkNotNull(items.first().string("handle"))
        client.send("""{"id":12,"type":"fill_card",$page,"handle":"$handle"}""")
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals(origin, assertIs<BrowserOperation.FillCard>(prompt.operation).targets.brand)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("Visa", client.receive()?.string("brand"))
    }

    private val provider = DGeneratorEmailRelay(
        id = "123",
        name = "Personal",
        type = "test",
        data = persistentMapOf("apiKey" to "example-key"),
        createdDate = Instant.fromEpochSeconds(1),
    )

    private val listAliasProviders = """{"id":10,"type":"list_email_alias_providers","url":"$PAGE"}"""

    private fun createAlias(handle: String, url: String = PAGE, privateWindow: Boolean = false) =
        """{"id":11,"type":"create_email_alias","handle":"$handle","url":"$url","private_window":$privateWindow}"""

    private suspend fun BrowserClient.provider(): JsonObject =
        (callSkippingEvents(listAliasProviders).getValue("providers") as JsonArray).single().jsonObject

    @Test
    fun `a queued response still reports an alias that was created`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.aliasProviders.value = listOf(provider)
        val client = paired(fixture)
        val handle = checkNotNull(client.provider().string("handle"))
        val reply = fixture.queuedRelease(client, createAlias(handle), approve = null)
        assertEquals("alias@example.net", reply.string("alias"))
        assertEquals(1, fixture.generated.size)
    }

    @Test
    fun `aliases omit the site and record only normal windows`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.aliasProviders.value = listOf(provider, provider.copy(id = "2", type = "missing"))
        fixture.urlBlocks.value = listOf(urlBlock(UrlBlockScope.SAVE))
        val client = paired(fixture)
        val entry = client.provider()
        assertEquals(setOf("handle", "name", "service"), entry.keys)
        assertEquals("Personal", entry.string("name"))
        assertEquals("Test Provider", entry.string("service"))
        assertTrue(fixture.generated.isEmpty())
        val handle = checkNotNull(entry.string("handle"))
        assertEquals("alias@example.net", client.call(createAlias(handle, privateWindow = true)).string("alias"))
        assertTrue(fixture.generatorHistory.isEmpty())
        val (context, config) = fixture.generated.single()
        assertNull(context.host)
        assertEquals(provider, assertIs<PasswordGeneratorConfig.EmailRelay>(config).config)
        assertEquals("alias@example.net", client.call(createAlias(handle)).string("alias"))
        val history = fixture.generatorHistory.single()
        assertTrue(history.isEmailRelay && history.isUsername && !history.isPassword)
        assertEquals("alias@example.net", history.value.message())
        fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_CREATE_EMAIL_ALIAS).single()
    }

    @Test
    fun `provider handles respect edits locks origins and blocks`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.aliasProviders.value = listOf(provider)
        val client = paired(fixture)
        val handle = checkNotNull(client.provider().string("handle"))
        assertEquals("invalid_request", client.call(createAlias(handle, "https://sub.example.com")).string("error"))
        fixture.urlBlocks.value = listOf(urlBlock(UrlBlockScope.ALL))
        assertEquals("not_allowed", client.call(listAliasProviders).string("error"))
        assertEquals("not_allowed", client.call(createAlias(handle)).string("error"))
        fixture.urlBlocks.value = emptyList()
        fixture.aliasProviders.value = listOf(provider.copy(data = persistentMapOf("apiKey" to "other")))
        assertEquals("invalid_request", client.call(createAlias(handle)).string("error"))
        fixture.aliasProviders.value = listOf(provider)
        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(createAlias(handle)).string("error"))
        fixture.unlock()
        assertEquals("invalid_request", client.callSkippingEvents(createAlias(handle)).string("error"))
        assertTrue(fixture.generated.isEmpty())
    }

    @Test
    fun `provider failures are opaque and a lock during creation withholds the address`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.aliasProviders.value = listOf(provider)
        val client = paired(fixture)
        val handle = checkNotNull(client.provider().string("handle"))
        fixture.createAlias = { error("private provider details") }
        val failure = client.call(createAlias(handle))
        assertEquals("not_allowed", failure.string("error"))
        assertEquals(setOf("id", "ok", "error"), failure.keys)
        fixture.createAlias = {
            fixture.lock()
            "withheld@example.net"
        }
        assertEquals("vault_locked", client.callSkippingEvents(createAlias(handle)).string("error"))
    }

    @Test
    fun `suggest lists the logins of the page's site with their handles`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", uri = "https://example.com", totp = TOTP)
        fixture.login("b", uri = "https://other.org")
        // An account the user hid, an item in the trash, and an item of another type.
        fixture.profiles.value += createProfile("hidden", hidden = true)
        fixture.login("c", accountId = "hidden")
        val deleted = fixture.login("d")
        val trashed = deleted.copy(deletedDate = Instant.fromEpochSeconds(1))
        fixture.ciphers.value = fixture.ciphers.value - deleted + trashed
        fixture.ciphers.value += createSecret(
            id = "e",
            name = "Example card",
            accountId = ACCOUNT_ID,
            type = DSecret.Type.Card,
            uris = listOf(DSecret.Uri(uri = "https://example.com")),
        )
        val client = paired(fixture)

        val response = client.call(suggest(10, "https://login.example.com/sign-in?next=/"))
        assertEquals(false, response.bool("blocked"))
        assertEquals(false, response.bool("save_blocked"))
        assertEquals(false, response.bool("truncated"))
        val item = response.items().single()
        assertEquals("Login a", item.string("name"))
        assertEquals("alice", item.string("username"))
        assertEquals("Work", item.string("account"))
        assertEquals(true, item.bool("has_password"))
        assertEquals(true, item.bool("has_totp"))
        assertEquals(false, item.bool("reprompt"))
        assertNull(item["passkeys"])
        val handle = checkNotNull(item.string("handle"))
        assertTrue(handle.length in 1..64)
        // The item keeps its handle on the site for the session.
        val again = client.call(suggest(11, "https://www.example.com/"))
        assertEquals(handle, again.items().single().string("handle"))
        // Nothing reaches the request log.
        delay(100)
        assertTrue(fixture.recorded().none { it.request != CliAgentUsageHistoryRequestType.BROWSER_PAIR })
    }

    @Test
    fun `suggest of a blocked page lists nothing`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        fixture.urlBlocks.value = listOf(
            DGlobalUrlBlock(
                name = "Example",
                description = "",
                uri = "https://example.com",
                mode = MatchDetection.Domain,
                createdDate = Instant.fromEpochSeconds(0),
                enabled = true,
                exposed = false,
            ),
        )
        val client = paired(fixture)

        val response = client.call(suggest(10, "https://login.example.com/"))
        assertEquals(true, response.bool("blocked"))
        assertEquals(true, response.bool("save_blocked"))
        assertTrue(response.items().isEmpty())
        // Saving is refused there as well.
        assertEquals("not_allowed", client.call(save(11, "https://example.com", "bob")).string("error"))
    }

    @Test
    fun `a rule of saving only fills, and refuses to save`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.SAVE))
        val client = paired(fixture)

        val response = client.call(suggest(10, "https://login.example.com/"))
        assertEquals(false, response.bool("blocked"))
        assertEquals(true, response.bool("save_blocked"))
        val handle = checkNotNull(response.items().single().string("handle"))
        assertEquals("secret-a", approve(fixture, client, fill(11, handle, PAGE)).string("password"))
        assertEquals("not_allowed", client.call(save(12, PAGE, "bob")).string("error"))
        assertTrue(fixture.service.saves.value.isEmpty())

        // A rule that is off blocks nothing.
        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.SAVE, enabled = false))
        assertEquals(false, client.call(suggest(13, PAGE)).bool("save_blocked"))
    }

    @Test
    fun `suggest of no kinds lists nothing, and tells only the blocks of the page`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        fixture.used("a", seconds = 1)
        val client = paired(fixture)

        // The save bar's check: whether saving is blocked there, without the logins.
        for ((id, block) in listOf(10 to null, 11 to UrlBlockScope.SAVE, 12 to UrlBlockScope.ALL)) {
            fixture.urlBlocks.value = listOfNotNull(block?.let { urlBlock(scope = it) })
            val response = client.call(suggestNoKinds(id, PAGE))
            assertEquals(block == UrlBlockScope.ALL, response.bool("blocked"), "$block")
            assertEquals(block != null, response.bool("save_blocked"), "$block")
            assertEquals(false, response.bool("truncated"), "$block")
            assertTrue(response.items().isEmpty(), "$block")
        }
        // The logins are still there.
        fixture.urlBlocks.value = emptyList()
        assertEquals(listOf("Login a"), client.call(suggest(13, PAGE)).items().names())
    }

    @Test
    fun `never_save adds a rule of saving only for the site`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)

        val before = Clock.System.now()
        val response = client.call(neverSave(10, "https://login.example.com/sign-in?next=/"))
        assertEquals(setOf("id", "ok"), response.keys)
        assertEquals(true, response.bool("ok"))
        val rule = fixture.urlBlocks.value.single()
        assertEquals("login.example.com", rule.name)
        assertEquals("", rule.description)
        assertEquals("https://login.example.com", rule.uri)
        assertEquals(MatchDetection.Domain, rule.mode)
        assertEquals(true, rule.enabled)
        assertEquals(true, rule.exposed)
        assertEquals(UrlBlockScope.SAVE, rule.scope)
        assertTrue(rule.createdDate in before..Clock.System.now())

        // The whole site: it still fills, and never offers to save.
        val suggested = client.call(suggest(11, "https://www.example.com/"))
        assertEquals(true, suggested.bool("save_blocked"))
        assertEquals(1, suggested.items().size)
        // Saving is blocked there already: nothing more to add.
        assertEquals(true, client.call(neverSave(12, PAGE)).bool("ok"))
        assertEquals(listOf(rule), fixture.urlBlocks.value)

        val log = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_NEVER_SAVE, count = 2)
        assertEquals(17L, log.first().request.code)
        log.forEach { entry ->
            assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, entry.response)
            assertEquals("Google Chrome", entry.clientName)
        }
        assertEquals(
            setOf("https://login.example.com", "https://example.com"),
            log.map { it.browserDetails.pageOrigin }.toSet(),
        )
    }

    @Test
    fun `never_save adds nothing where a rule of autofill and saving blocks the page`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.ALL))
        val client = paired(fixture)

        assertEquals(true, client.call(neverSave(10, PAGE)).bool("ok"))
        assertEquals(UrlBlockScope.ALL, fixture.urlBlocks.value.single().scope)
    }

    @Test
    fun `never_save checks its fields, the capability and the vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = paired(fixture)

        assertEquals("invalid_request", client.call(neverSave(10, "example.com")).string("error"))
        assertEquals("invalid_request", client.call(neverSave(11, "file:///etc/passwd")).string("error"))
        assertEquals("invalid_request", client.call("""{"id":12,"type":"never_save"}""").string("error"))
        // A rule the app can't store.
        fixture.addUrlBlockFails = true
        assertEquals("not_allowed", client.call(neverSave(13, PAGE)).string("error"))
        fixture.addUrlBlockFails = false

        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(neverSave(14, PAGE)).string("error"))
        assertTrue(fixture.urlBlocks.value.isEmpty())

        val other = fixture.connect()
        other.call("""{"id":1,"type":"hello","protocol":2,"capabilities":[]}""")
        assertEquals("not_supported", other.call(neverSave(2, PAGE)).string("error"))
    }

    @Test
    fun `suggest returns at most 50 items`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        repeat(51) { fixture.login("$it") }
        val client = paired(fixture)

        val response = client.call(suggest(10, PAGE))
        assertEquals(true, response.bool("truncated"))
        assertEquals(50, response.items().size)
    }

    @Test
    fun `suggest lists the logins used on this device first, the one used last marked`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        listOf("a", "b", "c", "d").forEach { fixture.login(it) }
        val client = paired(fixture)
        val matchOrder = client.call(suggest(10, PAGE)).items().names()

        fixture.used("c", seconds = 1)
        fixture.used("b", seconds = 2)
        fixture.used("c", seconds = 3)
        var items = client.call(suggest(11, PAGE)).items()
        var used = listOf("Login c", "Login b")
        // The logins never used keep the order of the match.
        assertEquals(used + matchOrder.filter { it !in used }, items.names())
        assertEquals(true, items.first().bool("last_used"))
        assertTrue(items.drop(1).all { it["last_used"] == null })

        // A fill is a use.
        val handle = checkNotNull(items.single { it.string("name") == "Login d" }.string("handle"))
        approve(fixture, client, fill(12, handle, PAGE))
        items = client.call(suggest(13, PAGE)).items()
        used = listOf("Login d") + used
        assertEquals(used + matchOrder.filter { it !in used }, items.names())
        assertEquals(listOf(true, null, null, null), items.map { it.bool("last_used") })
    }

    @Test
    fun `suggest keeps the order of the match and marks nothing without a use of a match`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        listOf("a", "b", "c").forEach { fixture.login(it) }
        fixture.login("x", uri = "https://other.org")
        val client = paired(fixture)
        val matched = client.call(suggest(10, PAGE)).items()
        assertEquals(3, matched.size)
        assertTrue(matched.all { it["last_used"] == null })

        // A use of a login of another site.
        fixture.used("x", seconds = 1)
        val other = client.call(suggest(11, PAGE)).items()
        assertEquals(matched.names(), other.names())
        assertTrue(other.all { it["last_used"] == null })

        // A history the app can't read.
        fixture.used("c", seconds = 2)
        fixture.lastUsedFails = true
        val unread = client.call(suggest(12, PAGE)).items()
        assertEquals(matched.names(), unread.names())
        assertTrue(unread.all { it["last_used"] == null })
        assertTrue(fixture.log.messages.any { it.startsWith("Failed to read the last use") })
    }

    @Test
    fun `suggest counts a passkey sign-in as a use`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val passkeys = mapOf(
            "a" to fixture.passkeyLogin("a"),
            // A login of another site with a passkey of the page.
            "b" to fixture.passkeyLogin("b", uri = "https://other.org", userName = "bob"),
        )
        val client = paired(fixture)
        val matchOrder = client.call(suggestPasskeys(10)).items().names()
        assertEquals(setOf("Login a", "Login b"), matchOrder.toSet())

        // The one listed last signs in with its passkey.
        val id = fixture.ciphers.value.single { it.name == matchOrder.last() }.id
        synchronized(fixture.passkeyHistory) {
            fixture.passkeyHistory += AddCipherUsedPasskeyHistoryRequest(
                accountId = ACCOUNT_ID,
                cipherId = id,
                credentialId = passkeys.getValue(id).credential.credentialId,
                instant = Instant.fromEpochSeconds(1),
            )
        }
        val items = client.call(suggestPasskeys(11)).items()
        assertEquals(matchOrder.reversed(), items.names())
        assertEquals(listOf(true, null), items.map { it.bool("last_used") })
    }

    @Test
    fun `a login listed only for its passkey gets a handle that isn't matched`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a")
        // A login of another site, with a passkey of a relying party that lists the page among its related origins.
        fixture.passkeyLogin("b", rpId = "other.org", userName = "bob")
        fixture.wellKnown["other.org"] = """{"origins":["https://example.com"]}"""
        val client = paired(fixture)
        val request = """{"id":10,"type":"suggest","url":"$PAGE","kinds":["login","passkey"],"rp_id":"other.org"}"""
        val items = client.call(request).items().associateBy { it.string("name") }
        assertEquals(setOf("Login a", "Login b"), items.keys)
        assertEquals(1, (items.getValue("Login b").getValue("passkeys") as JsonArray).size)

        // The login of the page fills without a prompt.
        val login = checkNotNull(items.getValue("Login a").string("handle"))
        assertEquals("secret-a", client.call(fill(11, login, PAGE)).string("password"))
        // The other one always asks, and offers to add the page.
        client.send(fill(12, checkNotNull(items.getValue("Login b").string("handle")), PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val release = assertIs<BrowserOperation.Fill>(prompt.operation).release
        assertEquals(false, release.matched)
        assertEquals("https://example.com", release.addUri)
        fixture.service.respondToApproval(prompt.id, approved = false)
        assertEquals("user_denied", client.receive()?.string("error"))
    }

    @Test
    fun `a login listed only for a name alike the page isn't matched, and its fill asks`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("alike", name = "Example")
        fixture.ciphers.value = fixture.ciphers.value.map { it.copy(uris = emptyList()) }
        val client = paired(fixture)
        val item = client.call(suggest(10, PAGE)).items().single()
        assertEquals("Example", item.string("name"))
        assertEquals(false, item.bool("matched"))
        assertNull(item["uris"])
        assertNull(item["uri_count"])

        // Always asks, even with never ask, and offers to add the page.
        client.send(fill(11, checkNotNull(item.string("handle")), PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val release = assertIs<BrowserOperation.Fill>(prompt.operation).release
        assertEquals(false, release.matched)
        assertEquals("https://example.com", release.addUri)
        fixture.service.respondToApproval(prompt.id, approved = false)
        assertEquals("user_denied", client.receive()?.string("error"))
    }

    @Test
    fun `suggest tells the URIs, the folder and the last change of an item`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.folders.value = listOf(
            folder("folder", name = "Banking"),
            // A folder of another account with the same ID isn't the item's.
            folder("folder", name = "Other", accountId = "other"),
        )
        val login = fixture.login("a")
        val revisionDate = Instant.parse("2026-01-02T03:04:05Z")
        val uris = listOf("https://example.com") + (1..6).map { "https://site$it.org" }
        fixture.ciphers.value = listOf(
            login.copy(
                folderId = "folder",
                revisionDate = revisionDate,
                uris = uris.map { DSecret.Uri(uri = it) },
            ),
        )
        val client = paired(fixture)

        val item = client.call(suggest(10, PAGE)).items().single()
        assertEquals(true, item.bool("matched"))
        assertEquals(uris.take(5), (item.getValue("uris") as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(7, item.int("uri_count"))
        assertEquals("Banking", item.string("folder"))
        assertEquals("2026-01-02T03:04:05Z", item.string("revision_date"))

        // At most 5 URIs need no count; an unknown folder has no name.
        fixture.ciphers.value = listOf(
            login.copy(folderId = "gone", uris = uris.take(5).map { DSecret.Uri(uri = it) }),
        )
        val few = client.call(suggest(11, PAGE)).items().single()
        assertEquals(5, (few.getValue("uris") as JsonArray).size)
        assertNull(few["uri_count"])
        assertNull(few["folder"])
    }

    @Test
    fun `suggest leaves out a URI past the length cap, and counts it`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val login = fixture.login("a")
        val long = "data:text/plain," + "a".repeat(BrowserVaultOperations.MAX_ITEM_URI_LENGTH)
        val uris = listOf("https://example.com", long, "https://site.org")
        fixture.ciphers.value = listOf(login.copy(uris = uris.map { DSecret.Uri(uri = it) }))
        val client = paired(fixture)

        val item = client.call(suggest(10, PAGE)).items().single()
        // Left out, not cut: the listed ones keep their order.
        assertEquals(
            listOf("https://example.com", "https://site.org"),
            (item.getValue("uris") as JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(3, item.int("uri_count"))
    }

    @Test
    fun `a matched handle doesn't stay matched through a name alike the page`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        val login = fixture.login("a", name = "Example")
        val client = paired(fixture)
        val item = client.call(suggest(10, PAGE)).items().single()
        assertEquals(true, item.bool("matched"))
        val handle = checkNotNull(item.string("handle"))
        assertEquals("secret-a", client.call(fill(11, handle, PAGE)).string("password"))

        // Without its URIs, only its name lists it.
        fixture.ciphers.value = listOf(login.copy(uris = emptyList()))
        assertEquals(false, client.call(suggest(12, PAGE)).items().single().bool("matched"))
        client.send(fill(13, handle, PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals(false, assertIs<BrowserOperation.Fill>(prompt.operation).release.matched)
        fixture.service.respondToApproval(prompt.id, approved = false)
        assertEquals("user_denied", client.receive()?.string("error"))
    }

    @Test
    fun `a blocked URI covers the equivalent domains of every account`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        // A group of an account without logins: a rule belongs to no account.
        fixture.equivalentDomains.value = listOf(
            DEquivalentDomains(
                id = "group",
                accountId = "other",
                global = false,
                excluded = false,
                domains = listOf("example.com", "example.net"),
            ),
        )
        fixture.login("a", uri = "https://example.net")
        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.SAVE))
        val client = paired(fixture)

        val saveOnly = client.call(suggest(10, "https://example.net/"))
        assertEquals(false, saveOnly.bool("blocked"))
        assertEquals(true, saveOnly.bool("save_blocked"))
        assertEquals("not_allowed", client.call(save(11, "https://example.net/", "bob")).string("error"))
        // A site of no group isn't covered.
        assertEquals(false, client.call(suggest(12, "https://example.org/")).bool("save_blocked"))

        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.ALL))
        val blocked = client.call(suggest(13, "https://example.net/"))
        assertEquals(true, blocked.bool("blocked"))
        assertTrue(blocked.items().isEmpty())
    }

    @Test
    fun `on an http page, only a login saved for http fills without a prompt`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", uri = "https://example.com")
        fixture.login("b", uri = "http://example.com")
        // A URI without a scheme doesn't name `http://` either.
        fixture.login("c", uri = "example.com")
        val client = paired(fixture)
        val items = client.call(suggest(10, HTTP_PAGE)).items().associateBy { it.string("name") }
        assertEquals(setOf("Login a", "Login b", "Login c"), items.keys)
        fun handleOf(name: String) = checkNotNull(items.getValue(name).string("handle"))

        assertEquals("secret-b", client.call(fill(11, handleOf("Login b"), HTTP_PAGE)).string("password"))
        // The others always ask, warn, and offer to add the http page.
        assertUnmatchedFill(fixture, client, fill(12, handleOf("Login a"), HTTP_PAGE))
        assertUnmatchedFill(fixture, client, fill(13, handleOf("Login c"), HTTP_PAGE))
        // A matched handle asks once its login names `https://` only.
        fixture.ciphers.value = fixture.ciphers.value.map { cipher ->
            if (cipher.id == "b") cipher.copy(uris = listOf(DSecret.Uri(uri = "https://example.com"))) else cipher
        }
        assertUnmatchedFill(fixture, client, fill(14, handleOf("Login b"), HTTP_PAGE))
    }

    @Test
    fun `a host with a trailing dot or in capitals is the same host`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", uri = "https://bank.com")
        val client = paired(fixture)
        assertEquals(listOf("Login a"), client.call(suggest(10, "https://Bank.com./")).items().names())

        // A rule of the host blocks every spelling of it.
        fixture.urlBlocks.value = listOf(
            urlBlock(scope = UrlBlockScope.ALL).copy(uri = "https://bank.com", mode = MatchDetection.Host),
        )
        for ((id, url) in listOf(11 to "https://bank.com./", 12 to "https://BANK.com/sign-in")) {
            assertEquals(true, client.call(suggest(id, url)).bool("blocked"), url)
        }
    }

    @Test
    fun `an item whose collections hide passwords says so, and still fills`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.collections.value = listOf(
            collection("hidden", hidePasswords = true),
            collection("shown", hidePasswords = false),
            // Of another account: it doesn't apply.
            collection("shown", hidePasswords = true, accountId = "other"),
        )
        fixture.login("a", name = "Hidden")
        fixture.login("b", name = "Mixed")
        fixture.login("c", name = "Plain")
        fixture.ciphers.value = fixture.ciphers.value.map { cipher ->
            when (cipher.id) {
                "a" -> cipher.copy(collectionIds = setOf("hidden"))
                "b" -> cipher.copy(collectionIds = setOf("hidden", "shown"))
                else -> cipher
            }
        }
        val client = paired(fixture)

        val items = client.call(suggest(10, PAGE)).items().associateBy { it.string("name") }
        assertEquals(
            mapOf<String?, Boolean?>("Hidden" to true, "Mixed" to null, "Plain" to null),
            items.mapValues { (_, item) -> item.bool("password_hidden") },
        )
        val search = """{"id":11,"type":"search","query":"hidden","url":"$PAGE"}"""
        assertEquals(true, client.call(search).items().single().bool("password_hidden"))
        // A fill still releases the password.
        val handle = checkNotNull(items.getValue("Hidden").string("handle"))
        assertEquals("secret-a", client.call(fill(12, handle, PAGE)).string("password"))
    }

    @Test
    fun `popup links are page independent and omit credentials patterns and hidden items`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val plain = fixture.login("plain", name = "Personal")
        val favorite = fixture.login("fav", name = "Work")
        val pattern = DSecret.Uri(uri = "https://example.com/.*", match = DSecret.Uri.MatchType.RegularExpression)
        val site = DSecret.Uri(uri = "https://example.com/projects")
        fixture.ciphers.value = listOf(
            plain,
            favorite.copy(
                favorite = true,
                uris = listOf(pattern, DSecret.Uri(uri = "androidapp://test"), site, site),
            ),
            favorite.copy(id = "other", favorite = true, name = "Another"),
            favorite.copy(id = "app", favorite = true, uris = listOf(pattern)),
            favorite.copy(id = "private", favorite = true, uris = listOf(DSecret.Uri(uri = "https://u:p@example.org"))),
            favorite.copy(id = "archive", favorite = true, archivedDate = Instant.fromEpochSeconds(1)),
        )
        val client = paired(fixture)
        val favorites = """{"id":10,"type":"list_links"}"""
        val items = client.call(favorites).items()
        assertEquals(listOf("Another", "Work"), items.names())
        assertEquals(setOf("name", "uris"), items.last().keys)
        assertEquals("""["https://example.com/projects"]""", items.last()["uris"].toString())
        assertEquals(listOf("Work"), client.call("""{"id":11,"type":"list_links","offset":1}""").items().names())
        assertEquals(listOf("Personal"), client.call("""{"id":12,"type":"list_links","query":"per"}""").items().names())
        assertEquals("invalid_request", client.call("""{"id":13,"type":"list_links","offset":-1}""").string("error"))
        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(favorites).string("error"))
    }

    @Test
    fun `link pages include favorites beyond the page search cap`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val item = fixture.login("base", name = "Base")
        fixture.ciphers.value = List(51) { i ->
            item.copy(id = i.toString(), name = "Favorite $i", favorite = true)
        }
        val client = paired(fixture)
        val first = client.call("""{"id":10,"type":"list_links"}""")
        assertEquals(50, first.items().size)
        assertEquals(true, first.bool("truncated"))
        val last = client.call("""{"id":11,"type":"list_links","offset":50}""")
        assertEquals(false, last.bool("truncated"))
        assertEquals(1, last.items().size)
        assertEquals(51, (first.items() + last.items()).names().toSet().size)
    }

    @Test
    fun `a favorite item says so`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", name = "Favorite")
        fixture.login("b", name = "Plain")
        fixture.ciphers.value = fixture.ciphers.value.map { cipher ->
            if (cipher.id == "a") cipher.copy(favorite = true) else cipher
        }
        val client = paired(fixture)

        val items = client.call(suggest(10, PAGE)).items().associateBy { it.string("name") }
        assertEquals(
            mapOf<String?, Boolean?>("Favorite" to true, "Plain" to null),
            items.mapValues { (_, item) -> item.bool("favorite") },
        )
        val search = """{"id":11,"type":"search","query":"favorite","url":"$PAGE"}"""
        assertEquals(true, client.call(search).items().single().bool("favorite"))
    }

    @Test
    fun `suggest keeps the login used last when more than 50 match`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        repeat(51) { fixture.login("$it") }
        val client = paired(fixture)
        val listed = client.call(suggest(10, PAGE)).items().names()
        val cut = fixture.ciphers.value.single { it.name !in listed }

        fixture.used(cut.id, seconds = 1)
        val response = client.call(suggest(11, PAGE))
        assertEquals(true, response.bool("truncated"))
        val items = response.items()
        assertEquals(50, items.size)
        assertEquals(cut.name, items.first().string("name"))
        assertEquals(true, items.first().bool("last_used"))
    }

    @Test
    fun `suggest checks its fields and the vault`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)

        assertEquals("invalid_request", client.call(suggest(10, "example.com")).string("error"))
        assertEquals("invalid_request", client.call(suggest(11, "file:///etc/passwd")).string("error"))
        val passkeys = """{"id":12,"type":"suggest","url":"$PAGE","kinds":["passkey"]}"""
        assertEquals("invalid_request", client.call(passkeys).string("error"))
        // No login of the page has a passkey.
        val withRpId = """{"id":13,"type":"suggest","url":"$PAGE","kinds":["passkey"],"rp_id":"example.com"}"""
        assertTrue(client.call(withRpId).items().isEmpty())

        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(suggest(14, PAGE)).string("error"))
    }

    @Test
    fun `fill asks once, then the approval window covers the item on the site`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, "https://login.example.com/")

        client.send(fill(11, handle, "https://login.example.com/"))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val operation = assertIs<BrowserOperation.Fill>(prompt.operation)
        assertEquals("https://login.example.com", operation.release.origin)
        assertEquals("https://example.com", operation.release.site)
        assertEquals("Login a", operation.release.name)
        assertEquals("alice", operation.release.username)
        assertEquals("Work", operation.release.accountName)
        assertEquals(false, operation.release.reprompt)
        assertEquals(1.hours, operation.release.approvalWindow)
        assertEquals("Google Chrome", prompt.pairingName)
        fixture.service.respondToApproval(prompt.id, approved = true)
        val first = checkNotNull(client.receive())
        assertEquals("alice", first.string("username"))
        assertEquals("secret-a", first.string("password"))
        assertEquals(listOf("a"), fixture.autofillHistory.map { it.cipherId })

        // Another page of the same site.
        val second = client.call(fill(12, handle, "https://www.example.com/account"))
        assertEquals("secret-a", second.string("password"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `fill and totp name the top-level site of a frame of another site in the prompt`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE, topOrigin = "https://shop.example.net"))
        var prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        val fill = assertIs<BrowserOperation.Fill>(prompt.operation).release
        assertEquals("https://example.com", fill.site)
        assertEquals("https://example.net", fill.topSite)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("secret-a", client.receive()?.string("password"))

        client.send(totp(12, handle, topOrigin = "http://example.com"))
        prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        // Another scheme is another site.
        assertEquals("http://example.com", assertIs<BrowserOperation.Totp>(prompt.operation).release.topSite)
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals(true, client.receive()?.bool("ok"))

        // A page of the same site names none.
        val sameSite = listOf(
            13 to fill(13, handle, PAGE),
            14 to fill(14, handle, PAGE, "https://www.example.com"),
        )
        for ((id, request) in sameSite) {
            client.send(request)
            prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            assertNull(assertIs<BrowserOperation.Fill>(prompt.operation).release.topSite, "$id")
            fixture.service.respondToApproval(prompt.id, approved = true)
            assertEquals("secret-a", client.receive()?.string("password"))
        }
    }

    @Test
    fun `a frame of another site always asks, even with never ask`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        assertEquals("secret-a", client.call(fill(11, handle, PAGE)).string("password"))

        // Approving one doesn't cover the next.
        val framed = listOf(
            fill(12, handle, PAGE, topOrigin = SHOP_ORIGIN),
            fill(13, handle, PAGE, topOrigin = SHOP_ORIGIN),
            totp(14, handle, topOrigin = SHOP_ORIGIN),
        )
        for (request in framed) {
            client.send(request)
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            val release = assertIs<BrowserOperation.Release>(prompt.operation).release
            assertEquals("https://example.com", release.site, request)
            assertEquals("https://example.net", release.topSite, request)
            // The prompt says that it asks every time.
            assertEquals(Duration.ZERO, release.approvalWindow, request)
            fixture.service.respondToApproval(prompt.id, approved = true)
            assertEquals(true, client.receive()?.bool("ok"), request)
        }
    }

    @Test
    fun `a frame of the same site follows the approval window`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, LOGIN_PAGE)

        val framed = client.call(fill(11, handle, LOGIN_PAGE, topOrigin = "https://example.com"))
        assertEquals("secret-a", framed.string("password"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `an approval covers a frame of the same site, never one of another site`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        // Approving a frame of another site remembers nothing.
        approve(fixture, client, fill(11, handle, PAGE, topOrigin = SHOP_ORIGIN))
        approve(fixture, client, fill(12, handle, PAGE))
        val sameSite = client.call(fill(13, handle, LOGIN_PAGE, topOrigin = "https://www.example.com"))
        assertEquals("secret-a", sameSite.string("password"))
        assertTrue(fixture.service.approvals.value.isEmpty())
        // The approval of the site doesn't cover a frame of another site.
        approve(fixture, client, fill(14, handle, PAGE, topOrigin = SHOP_ORIGIN))
    }

    @Test
    fun `fill and totp take only an http or https origin as the top origin`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        val invalid = listOf(
            "",
            "null",
            "example.net",
            "https://example.net/",
            "https://example.net/cart",
            "https://example.net?next=1",
            "https://user@example.net",
            "file:///etc/passwd",
            "chrome-extension://abcdefghijklmnopabcdefghijklmnop",
        )
        var id = 11
        for (origin in invalid) {
            assertEquals("invalid_request", client.call(fill(id++, handle, PAGE, origin)).string("error"), origin)
            assertEquals("invalid_request", client.call(totp(id++, handle, topOrigin = origin)).string("error"), origin)
        }
        val mistyped = """{"id":${id++},"type":"fill","handle":"$handle","url":"$PAGE","top_origin":7}"""
        assertEquals("invalid_request", client.call(mistyped).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `a handle on another site is not allowed`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        assertEquals("not_allowed", client.call(fill(11, handle, "https://example.org/")).string("error"))
        // Another scheme is another site.
        assertEquals("not_allowed", client.call(fill(12, handle, "http://example.com/")).string("error"))
        assertEquals("invalid_request", client.call(fill(13, "unknown", PAGE)).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `another site of the same item asks again`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a").also { login ->
            fixture.ciphers.value = listOf(
                login.copy(
                    uris = login.uris + DSecret.Uri(uri = "https://example.org"),
                ),
            )
        }
        val client = paired(fixture)
        val com = client.handle(10, PAGE)
        val org = client.handle(11, "https://example.org/")

        approve(fixture, client, fill(12, com, PAGE))
        // Remembered on the first site only.
        assertEquals("secret-a", client.call(fill(13, com, PAGE)).string("password"))
        approve(fixture, client, fill(14, org, "https://example.org/"))
    }

    @Test
    fun `a rule enabled while the prompt is open stops the release`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.urlBlocks.value = listOf(urlBlock(scope = UrlBlockScope.ALL))
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("not_allowed", client.receive()?.string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `an item with master password re-prompt always asks, and needs the user's identity`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", reprompt = true)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE))
        var prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals(true, assertIs<BrowserOperation.Fill>(prompt.operation).release.reprompt)
        assertTrue(prompt.requiresIdentity)
        assertTrue(fixture.service.confirmIdentity(prompt.id) { true })
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("secret-a", client.receive()?.string("password"))

        // Asks again; approving without confirming the identity denies it.
        client.send(fill(12, handle, PAGE))
        prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals(false, fixture.service.confirmIdentity(prompt.id) { false })
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("user_denied", client.receive()?.string("error"))
    }

    @Test
    fun `re-prompt turned on while the prompt is open stops the release`() = browserTest { scope ->
        // Asks every time: an approval is remembered before the release is refused.
        val fixture = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        val login = fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        for (request in listOf(fill(11, handle, PAGE), totp(12, handle))) {
            fixture.ciphers.value = listOf(login)
            client.send(request)
            val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
            assertEquals(false, assertIs<BrowserOperation.Release>(prompt.operation).release.reprompt, request)
            assertEquals(false, prompt.requiresIdentity, request)
            fixture.ciphers.value = listOf(login.copy(reprompt = true))
            fixture.service.respondToApproval(prompt.id, approved = true)
            assertEquals("not_allowed", client.receive()?.string("error"), request)
        }
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `an item that stops matching while the prompt is open is not released`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val login = fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertEquals(true, assertIs<BrowserOperation.Fill>(prompt.operation).release.matched)
        fixture.ciphers.value = listOf(login.copy(uris = listOf(DSecret.Uri(uri = "https://example.org"))))
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("not_allowed", client.receive()?.string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `an approval with identity still covers an item that turned re-prompt off`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val login = fixture.login("a", reprompt = true)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertTrue(fixture.service.confirmIdentity(prompt.id) { true })
        fixture.ciphers.value = listOf(login.copy(reprompt = false))
        fixture.service.respondToApproval(prompt.id, approved = true)
        assertEquals("secret-a", client.receive()?.string("password"))
        assertEquals(listOf("a"), fixture.autofillHistory.map { it.cipherId })
    }

    @Test
    fun `a denied fill and a timed out fill are refused`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalTimeout = 300.milliseconds)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        client.send(fill(11, handle, PAGE))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        fixture.service.respondToApproval(prompt.id, approved = false)
        assertEquals("user_denied", client.receive()?.string("error"))

        assertEquals("approval_timeout", client.call(fill(12, handle, PAGE)).string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `locking the vault forgets the approvals`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        approve(fixture, client, fill(11, handle, PAGE))

        fixture.lock()
        assertEquals("vault_locked", client.callSkippingEvents(fill(12, handle, PAGE)).string("error"))
        fixture.unlock()
        fixture.vault.first { it == BrowserVaultState.UNLOCKED }
        approve(fixture, client, fill(13, handle, PAGE), skipEvents = true)
    }

    @Test
    fun `an approval window of zero asks every time, never ask asks never`() = browserTest { scope ->
        val always = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        always.login("a")
        val client = paired(always)
        val handle = client.handle(10, PAGE)
        approve(always, client, fill(11, handle, PAGE))
        approve(always, client, fill(12, handle, PAGE))

        val never = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        never.login("a")
        never.login("b", reprompt = true)
        val other = paired(never)
        val items = other.call(suggest(10, PAGE)).items().associateBy { it.string("name") }
        val login = checkNotNull(items.getValue("Login a").string("handle"))
        assertEquals("secret-a", other.call(fill(11, login, PAGE)).string("password"))
        // Re-prompt items still ask.
        val reprompt = checkNotNull(items.getValue("Login b").string("handle"))
        other.send(fill(12, reprompt, PAGE))
        val prompt = never.service.approvals.first { it.isNotEmpty() }.single()
        never.service.respondToApproval(prompt.id, approved = false)
        assertEquals("user_denied", other.receive()?.string("error"))
    }

    @Test
    fun `a totp step uses an existing grant without asking or granting access`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        assertEquals("not_allowed", client.call(totpStep(11, handle)).string("error"))
        approve(fixture, client, fill(12, handle, PAGE))
        assertEquals("123456", client.call(totpStep(13, handle)).string("code"))
        assertEquals("not_allowed", client.call(totpStep(14, handle, topOrigin = SHOP_ORIGIN)).string("error"))
    }

    @Test
    fun `a totp step requires a matched top-level HTTPS page even with never ask`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        val login = fixture.login("a", uri = HTTP_PAGE, totp = TOTP)
        val client = paired(fixture)
        val http = client.handle(10, HTTP_PAGE)
        assertEquals("123456", client.call(totp(11, http, HTTP_PAGE)).string("code"))
        assertEquals("not_allowed", client.call(totpStep(12, http, HTTP_PAGE)).string("error"))

        fixture.ciphers.value = listOf(login.copy(uris = listOf(DSecret.Uri(uri = PAGE))))
        val handle = client.handle(13, PAGE)
        val framed = totpStep(14, handle, topOrigin = "https://www.example.com")
        assertEquals("not_allowed", client.call(framed).string("error"))
        fixture.ciphers.value = listOf(login.copy(uris = emptyList()))
        assertEquals("not_allowed", client.call(totpStep(15, handle)).string("error"))
        assertTrue(fixture.service.approvals.value.isEmpty())
    }

    @Test
    fun `a totp step checks the item again after waiting for rollover`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        val login = fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        fixture.totpAt = {
            fixture.ciphers.value = listOf(login.copy(reprompt = true))
            "123456" to 25.milliseconds
        }
        assertEquals("not_allowed", client.call(totpStep(11, handle)).string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `a cancelled totp step stops waiting for rollover without recording a use`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        val generated = CompletableDeferred<Unit>()
        fixture.totpAt = {
            generated.complete(Unit)
            "123456" to 3.seconds
        }
        client.send(totpStep(11, handle))
        withTimeout(TIMEOUT) { generated.await() }
        client.send("""{"id":12,"type":"cancel","target":11}""")
        assertEquals("cancelled", client.receiveResponse(11).string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
        val log = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_TOTP).single()
        assertEquals(CliAgentUsageHistoryResponseType.CANCELLED, log.response)
    }

    @Test
    fun `a totp step rechecks a grant that expired during rollover`() = browserTest { scope ->
        val time = TestTimeSource()
        val fixture = BrowserFixture(scope, timeSource = time, approvalWindow = 10.seconds)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        approve(fixture, client, fill(11, handle, PAGE))
        fixture.totpAt = {
            time += 11.seconds
            "123456" to 25.milliseconds
        }
        assertEquals("not_allowed", client.call(totpStep(12, handle)).string("error"))
    }

    @Test
    fun `a lock during rollover stops the totp step`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        fixture.totpAt = {
            fixture.lock()
            "123456" to 25.milliseconds
        }
        assertEquals("vault_locked", client.callSkippingEvents(totpStep(11, handle)).string("error"))
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `a totp step refuses a final code outside its usable window`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        listOf(1.seconds, 30.seconds + 250.milliseconds).forEachIndexed { index, remaining ->
            var first = true
            fixture.totpAt = {
                val lifetime = if (first) 20.seconds else remaining
                first = false
                "123456" to lifetime
            }
            assertEquals("not_allowed", client.call(totpStep(11 + index, handle)).string("error"))
        }
        assertTrue(fixture.autofillHistory.isEmpty())
    }

    @Test
    fun `a totp step waits for the start of a code rounded into the next period`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        var start: Instant? = null
        fixture.totpAt = { now ->
            val boundary = start ?: (now + 250.milliseconds).also { start = it }
            "654321" to (boundary + 30.seconds - now)
        }
        assertEquals("654321", client.call(totpStep(11, handle)).string("code"))
        assertTrue(Clock.System.now() >= checkNotNull(start))
    }

    @Test
    fun `a private totp step waits for the new code and leaves no history`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        var expiration: Instant? = null
        fixture.totpAt = { now ->
            val end = expiration ?: (now + 100.milliseconds).also { expiration = it }
            if (now < end) "123456" to (end - now) else "654321" to 30.seconds
        }
        val request = """{"id":11,"type":"totp_step","handle":"$handle","url":"$PAGE","private_window":true}"""
        assertEquals("654321", client.call(request).string("code"))
        assertTrue(fixture.autofillHistory.isEmpty())
        assertTrue(fixture.recorded().none { it.request == CliAgentUsageHistoryRequestType.BROWSER_TOTP })
    }

    @Test
    fun `a totp step respects never ask, re-prompt and ask every time`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        val login = fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        assertEquals("123456", client.call(totpStep(11, handle)).string("code"))
        fixture.ciphers.value = listOf(login.copy(reprompt = true))
        assertEquals("not_allowed", client.call(totpStep(12, handle)).string("error"))

        val always = BrowserFixture(scope, approvalWindow = Duration.ZERO)
        always.login("a", totp = TOTP)
        val other = paired(always)
        val item = other.handle(10, PAGE)
        approve(always, other, fill(11, item, PAGE))
        assertEquals("not_allowed", other.call(totpStep(12, item)).string("error"))
        assertEquals("123456", approve(always, other, totp(13, item)).string("code"))
    }

    @Test
    fun `totp releases the current code of a time-based token`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", totp = TOTP)
        fixture.login("b", username = "bob")
        fixture.login("c", username = "carol", totp = HOTP)
        val client = paired(fixture)
        val items = client.call(suggest(10, PAGE)).items().associateBy { it.string("name") }
        assertEquals(false, items.getValue("Login c").bool("has_totp"))

        client.send(totp(11, checkNotNull(items.getValue("Login a").string("handle"))))
        val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
        assertIs<BrowserOperation.Totp>(prompt.operation)
        fixture.service.respondToApproval(prompt.id, approved = true)
        val response = checkNotNull(client.receive())
        assertEquals(setOf("id", "ok", "code"), response.keys)
        assertEquals("123456", response.string("code"))

        // Without a TOTP, or with a counter-based one.
        for ((id, name) in listOf(12 to "Login b", 13 to "Login c")) {
            val handle = checkNotNull(items.getValue(name).string("handle"))
            assertEquals("invalid_request", client.call(totp(id, handle)).string("error"))
        }
    }

    @Test
    fun `a fill that asks for the totp releases the current code too, once the user approves`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        val response = approve(fixture, client, fill(11, handle, PAGE, totp = true))
        assertEquals(setOf("id", "ok", "username", "password", "totp"), response.keys)
        assertEquals("secret-a", response.string("password"))
        assertEquals("123456", response.string("totp"))
    }

    @Test
    fun `a fill that asks for the totp releases no code while auto-copy is off`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.copyTotp.value = false
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        assertEquals(setOf("id", "ok", "username", "password"), client.call(fill(11, handle, PAGE, totp = true)).keys)
        // The user's own "Fill one-time password" still gets the code.
        assertEquals("123456", client.call(totp(12, handle)).string("code"))
    }

    @Test
    fun `a fill that doesn't ask for the totp releases no code`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        assertEquals(setOf("id", "ok", "username", "password"), client.call(fill(11, handle, PAGE)).keys)
    }

    @Test
    fun `a fill that asks for the totp of an item without a TOTP still fills`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.login("b", username = "bob")
        fixture.login("c", username = "carol", totp = HOTP)
        val client = paired(fixture)
        val items = client.call(suggest(10, PAGE)).items().associateBy { it.string("name") }

        // Without a TOTP, or with a counter-based one.
        for ((id, name) in listOf(11 to "Login b", 12 to "Login c")) {
            val handle = checkNotNull(items.getValue(name).string("handle"))
            val response = client.call(fill(id, handle, PAGE, totp = true))
            assertEquals(setOf("id", "ok", "username", "password"), response.keys, name)
        }
    }

    @Test
    fun `a fill that asks for the totp still fills when the code can't be generated`() = browserTest { scope ->
        val fixture = BrowserFixture(scope, approvalWindow = AGENT_APPROVAL_WINDOW_NEVER_ASK)
        fixture.totpCodeFails = true
        fixture.login("a", totp = TOTP)
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        val response = client.call(fill(11, handle, PAGE, totp = true))
        assertEquals(setOf("id", "ok", "username", "password"), response.keys)
        assertEquals("secret-a", response.string("password"))
        // The `totp` request has no code to answer with.
        assertEquals("invalid_request", client.call(totp(12, handle)).string("error"))
    }

    @Test
    fun `generate uses the saved settings of the password generator`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.screenState.value = mapOf(
            "generator@*" to mapOf(
                "password.length" to 24L,
                "password.include_symbols" to false,
                // A value of another type is ignored.
                "password.include_numbers" to "yes",
            ),
        )
        val client = paired(fixture)
        // No prompt, and no unlocked vault needed.
        fixture.lock()
        val response = client.callSkippingEvents(
            """{"id":10,"type":"generate","url":"https://login.example.com/sign-up"}""",
        )
        assertEquals("generated-1", response.string("password"))
        val (context, config) = fixture.generated.single()
        assertEquals("login.example.com", context.host)
        val password = assertIs<PasswordGeneratorConfig.Password>(config)
        assertEquals(24, password.length)
        assertTrue(password.symbolChars.isEmpty())
        assertTrue(password.numberChars.isNotEmpty())

        val bare = client.callSkippingEvents("""{"id":11,"type":"generate"}""")
        assertEquals("generated-2", bare.string("password"))
        assertNull(fixture.generated.last().first.host)
    }

    @Test
    fun `save opens a window with a new login, one per session`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)

        client.send(save(10, "https://login.example.com/sign-up", "bob", password = "new"))
        val request = fixture.service.saves.first { it.isNotEmpty() }.single()
        assertEquals("https", request.webScheme)
        assertEquals("login.example.com", request.webDomain)
        assertEquals("bob", request.username)
        assertEquals("new", request.password)
        assertNull(request.cipherId)
        assertEquals("Google Chrome", request.pairingName)
        fixture.service.onSaveShown(request.id)
        // No fields: the window is on screen.
        val opened = checkNotNull(client.receive())
        assertEquals(true, opened.bool("ok"))
        assertEquals(setOf("id", "ok"), opened.keys)

        // The window is still open.
        assertEquals("busy", client.call(save(11, PAGE, "carol")).string("error"))
        fixture.service.closeSave(request.id)
        client.send(save(12, PAGE, "carol"))
        val next = fixture.service.saves.first { it.isNotEmpty() }.single()
        fixture.service.onSaveShown(next.id)
        assertEquals(true, client.receive()?.bool("ok"))
    }

    @Test
    fun `save opens the login of the same site and username`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a", username = "alice", password = "old")
        fixture.login("b", username = "alice", password = "older")
        fixture.login("c", username = "alice", reprompt = true)
        val client = paired(fixture)

        client.send(save(10, PAGE, "alice", password = "new", previousPassword = "older"))
        val request = fixture.service.saves.first { it.isNotEmpty() }.single()
        // The one with the previous password; never one that asks for the master password.
        assertEquals("b", request.cipherId)
        assertEquals("new", request.password)
        fixture.service.closeSave(request.id)
        // Closed before it showed.
        assertEquals("user_denied", client.receive()?.string("error"))
    }

    @Test
    fun `save never opens a login the user can't edit`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        assertEquals("a", client.savedCipherId(fixture, save(10, PAGE, "alice")))

        // The window shows a new login instead.
        fixture.canWrite.value = false
        assertNull(client.savedCipherId(fixture, save(11, PAGE, "alice")))
    }

    @Test
    fun `save never opens a login that only its name ties to the page`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        // Its name is alike the page, which `suggest` counts.
        fixture.login("alike", name = "Example", uri = "https://shop.other.org", password = "old")
        val client = paired(fixture)
        assertEquals(listOf("Example"), client.call(suggest(10, PAGE)).items().names())
        // Not even with the previous password.
        assertNull(client.savedCipherId(fixture, save(11, PAGE, "alice", previousPassword = "old")))

        fixture.login("a", password = "other")
        assertEquals("a", client.savedCipherId(fixture, save(12, PAGE, "alice", previousPassword = "old")))
    }

    @Test
    fun `save needs the capability`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = fixture.connect()
        client.call("""{"id":1,"type":"hello","protocol":2,"capabilities":[]}""")
        assertEquals("not_supported", client.call(save(2, PAGE, "bob")).string("error"))
    }

    @Test
    fun `the request log records releases and pairings`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)
        approve(fixture, client, fill(11, handle, "https://login.example.com/"))
        client.send(fill(12, handle, PAGE))
        // Remembered: no prompt.
        client.receive()

        // Each row links to the pairing by its id.
        val pairingId = fixture.store.pairings().single().id
        val pair = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_PAIR).single()
        assertEquals(CliAgentUsageHistoryClient.BROWSER, pair.client)
        assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, pair.response)
        assertEquals("Google Chrome", pair.clientName)
        assertEquals(pairingId, pair.clientId)
        assertEquals(CHROME_ORIGIN, pair.browserDetails.extensionOrigin)
        assertNull(pair.browserDetails.pageOrigin)
        val fills = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_FILL, count = 2)
        fills.forEach { fill ->
            assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, fill.response)
            assertEquals("a", fill.cipherId)
            assertEquals("Google Chrome", fill.clientName)
            assertTrue(fill.caller.orEmpty().contains("Google Chrome"))
            assertEquals(pairingId, fill.clientId)
            assertEquals(CHROME_ORIGIN, fill.browserDetails.extensionOrigin)
            // The browser rows have no command line nor working directory.
            assertNull(fill.command)
            assertNull(fill.path)
        }
        assertEquals(
            setOf("https://login.example.com", "https://example.com"),
            fills.map { it.browserDetails.pageOrigin }.toSet(),
        )

        assertEquals("not_allowed", client.call(fill(13, handle, "https://example.org/")).string("error"))
        val refused = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_FILL, count = 3)
            .single { it.response == CliAgentUsageHistoryResponseType.FAILURE }
        assertEquals("not_allowed", refused.errorCode)
    }

    @Test
    fun `a fill of a private window records neither the request nor a use`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("a")
        val client = paired(fixture)
        val handle = client.handle(10, PAGE)

        assertEquals("secret-a", approve(fixture, client, privateFill(11, handle)).string("password"))
        assertTrue(fixture.autofillHistory.isEmpty())
        assertNull(client.call(suggest(12, PAGE)).items().single().bool("last_used"))
        // A refused one isn't recorded either.
        assertEquals("not_allowed", client.call(privateFill(13, handle, "https://example.org/")).string("error"))

        // A fill of a normal window records both; the approval covers it.
        assertEquals("secret-a", client.call(fill(14, handle, PAGE)).string("password"))
        val entry = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_FILL).single()
        assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, entry.response)
        assertEquals("a", entry.cipherId)
        assertEquals("https://example.com", entry.browserDetails.pageOrigin)
        assertEquals(listOf("a"), fixture.autofillHistory.map { it.cipherId })
        assertEquals(true, client.call(suggest(15, PAGE)).items().single().bool("last_used"))
        delay(100)
        assertEquals(listOf(entry), fixture.recorded().filter { it.request == entry.request })
    }

    @Test
    fun `never_save of a private window adds the rule, and records no request`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val client = paired(fixture)

        val request = """{"id":10,"type":"never_save","url":"$PAGE","private_window":true}"""
        assertEquals(true, client.call(request).bool("ok"))
        assertEquals("https://example.com", fixture.urlBlocks.value.single().uri)

        // One of a normal window is recorded.
        assertEquals(true, client.call(neverSave(11, PAGE)).bool("ok"))
        val entry = fixture.awaitRecorded(CliAgentUsageHistoryRequestType.BROWSER_NEVER_SAVE).single()
        assertEquals(CliAgentUsageHistoryResponseType.SUCCESS, entry.response)
        assertEquals("https://example.com", entry.browserDetails.pageOrigin)
        delay(100)
        assertEquals(listOf(entry), fixture.recorded().filter { it.request == entry.request })
    }
}

private const val PAGE = "https://example.com/"
private const val HTTP_PAGE = "http://example.com/"
private const val TOTP = "otpauth://totp/Example:alice?secret=JBSWY3DPEHPK3PXP&issuer=Example"
private const val HOTP = "otpauth://hotp/Example:alice?secret=JBSWY3DPEHPK3PXP&counter=0"

/** A page of the site of [PAGE] on another host. */
private const val LOGIN_PAGE = "https://login.example.com/"

/** The origin of a top-level page of another site than [PAGE]. */
private const val SHOP_ORIGIN = "https://shop.example.net"

private fun suggest(id: Int, url: String) = """{"id":$id,"type":"suggest","url":"$url"}"""

/** A `suggest` of no kinds, as the save bar checks the blocked URIs. */
private fun suggestNoKinds(id: Int, url: String) = """{"id":$id,"type":"suggest","url":"$url","kinds":[]}"""

/** A `suggest` of the logins and the passkeys of `example.com`. */
private fun suggestPasskeys(id: Int) =
    """{"id":$id,"type":"suggest","url":"$PAGE","kinds":["login","passkey"],"rp_id":"example.com"}"""

/** A `fill` of [url]; with [totp], it asks for the item's one-time password too. */
private fun fill(id: Int, handle: String, url: String, topOrigin: String? = null, totp: Boolean = false) =
    """{"id":$id,"type":"fill","handle":"$handle","url":"$url"${topOriginField(topOrigin)}${totpField(totp)}}"""

private fun totpStep(id: Int, handle: String, url: String = PAGE, topOrigin: String? = null) =
    """{"id":$id,"type":"totp_step","handle":"$handle","url":"$url"${topOriginField(topOrigin)}}"""

private fun totp(id: Int, handle: String, url: String = PAGE, topOrigin: String? = null) =
    """{"id":$id,"type":"totp","handle":"$handle","url":"$url"${topOriginField(topOrigin)}}"""

private fun topOriginField(origin: String?) = origin?.let { ""","top_origin":"$it"""" }.orEmpty()

private fun totpField(totp: Boolean) = if (totp) ""","totp":true""" else ""

/** A `fill` of [url] in a private window. */
private fun privateFill(id: Int, handle: String, url: String = PAGE) =
    """{"id":$id,"type":"fill","handle":"$handle","url":"$url","private_window":true}"""

private fun save(
    id: Int,
    url: String,
    username: String,
    password: String = "password",
    previousPassword: String? = null,
): String {
    val previous = previousPassword?.let { ""","previous_password":"$it"""" }.orEmpty()
    return """{"id":$id,"type":"save","url":"$url","username":"$username","password":"$password"$previous}"""
}

private fun neverSave(id: Int, url: String) = """{"id":$id,"type":"never_save","url":"$url"}"""

/** A blocked URI of the site `example.com`. */
private fun urlBlock(scope: UrlBlockScope, enabled: Boolean = true) = DGlobalUrlBlock(
    name = "Example",
    description = "",
    uri = "https://example.com",
    mode = MatchDetection.Domain,
    createdDate = Instant.fromEpochSeconds(0),
    enabled = enabled,
    exposed = false,
    scope = scope,
)

private fun JsonObject.items(): List<JsonObject> = (getValue("items") as JsonArray).map { it.jsonObject }

private fun List<JsonObject>.names(): List<String?> = map { it.string("name") }

private fun collection(id: String, hidePasswords: Boolean, accountId: String = ACCOUNT_ID) = DCollection(
    id = id,
    externalId = null,
    organizationId = null,
    accountId = accountId,
    revisionDate = Instant.fromEpochSeconds(0),
    name = id,
    readOnly = false,
    hidePasswords = hidePasswords,
)

private fun folder(id: String, name: String, accountId: String = ACCOUNT_ID) = DFolder(
    id = id,
    accountId = accountId,
    revisionDate = Instant.fromEpochSeconds(0),
    service = BitwardenService(),
    deleted = false,
    synced = true,
    name = name,
)

/** Records a use of the item [cipherId] at [seconds] after the epoch, as a fill does. */
private fun BrowserFixture.used(cipherId: String, seconds: Long) {
    val request = AddCipherOpenedHistoryRequest(
        accountId = ACCOUNT_ID,
        cipherId = cipherId,
        instant = Instant.fromEpochSeconds(seconds),
    )
    synchronized(autofillHistory) { autofillHistory += request }
}

/** The handle of the only login that matches the page of [url]. */
private suspend fun BrowserClient.handle(id: Int, url: String): String =
    checkNotNull(call(suggest(id, url)).items().single().string("handle"))

/**
 * Sends the `save` [request] and closes its window before it shows; returns
 * the item the window opened, or `null` for a new login.
 */
private suspend fun BrowserClient.savedCipherId(fixture: BrowserFixture, request: String): String? {
    send(request)
    val window = fixture.service.saves.first { it.isNotEmpty() }.single()
    fixture.service.closeSave(window.id)
    assertEquals("user_denied", receive()?.string("error"))
    return window.cipherId
}

/** Sends [request], skipping the events the app sends meanwhile; returns its response. */
private suspend fun BrowserClient.callSkippingEvents(request: String): JsonObject {
    send(request)
    return receiveResponse(idOf(request))
}

private fun idOf(request: String): Long = checkNotNull(Regex(""""id":(\d+)""").find(request))
    .groupValues[1]
    .toLong()

/** Sends [request], which prompts; approves the prompt and returns the response. */
private suspend fun approve(
    fixture: BrowserFixture,
    client: BrowserClient,
    request: String,
    skipEvents: Boolean = false,
): JsonObject {
    client.send(request)
    val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
    fixture.service.respondToApproval(prompt.id, approved = true)
    val response = if (skipEvents) client.receiveResponse(idOf(request)) else checkNotNull(client.receive())
    assertEquals(true, response.bool("ok"), response.toString())
    return response
}

/**
 * Sends the `fill` [request], which must prompt as for an item not saved for
 * the page, offering to add the `http` page; denies the prompt.
 */
private suspend fun assertUnmatchedFill(fixture: BrowserFixture, client: BrowserClient, request: String) {
    client.send(request)
    val prompt = fixture.service.approvals.first { it.isNotEmpty() }.single()
    val release = assertIs<BrowserOperation.Fill>(prompt.operation).release
    assertEquals(false, release.matched, request)
    assertEquals("http://example.com", release.addUri, request)
    fixture.service.respondToApproval(prompt.id, approved = false)
    assertEquals("user_denied", client.receive()?.string("error"))
}

/** Waits until the request log holds [count] entries of [type]. */
private suspend fun BrowserFixture.awaitRecorded(
    type: CliAgentUsageHistoryRequestType,
    count: Int = 1,
): List<AddCliAgentUsageHistoryRequest> = withTimeout(TIMEOUT) {
    var recorded = recorded().filter { it.request == type }
    while (recorded.size < count) {
        delay(10)
        recorded = recorded().filter { it.request == type }
    }
    recorded
}
