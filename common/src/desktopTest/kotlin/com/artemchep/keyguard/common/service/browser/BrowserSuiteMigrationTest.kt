package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserError
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserRequestException
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserSuite
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Browser suite discovery, migration and the minimum suite of a pairing. */
class BrowserSuiteMigrationTest {
    @Test
    fun `discovery selects the signed suite and grants no access`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val probe = fixture.connect(original.keyPair)
        val discovery = probe.call(
            """{"id":1,"type":"hello","protocol":2,"capabilities":[],"supported_suites":[6,3]}""",
        )
        assertEquals(JsonArray(listOf(6, 3).map(::JsonPrimitive)), discovery["supported_suites"])
        assertEquals(6, discovery.int("selected_suite"))
        assertEquals(false, discovery.bool("paired"))
        assertEquals("locked", discovery.string("vault"))
        assertEquals("not_allowed", probe.authorize(checkNotNull(original.runToken)).string("error"))
        val cancel = probe.call("""{"id":3,"type":"cancel","target":2}""")
        assertEquals("not_allowed", cancel.string("error"))
        assertEquals(true, fixture.connect(original.keyPair).hello().bool("paired"))
    }

    @Test
    fun `a replacement with the same identity resumes without a new comparison`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val pairings = BrowserPairings(fixture.store, fixture.vaultAccess, fixture.crypto)
        val key = fixture.crypto.seed(32)
        val pin = Base64.encode(fixture.crypto.seed(32))
        val replacement = BrowserSuite.SIGNED.copy(id = 9, prefix = "test-only")
        val approval = BrowserPairingDecision("Browser", pairings.prepareEnrollment(key, CHROME_ORIGIN))
        val enrolled = pairings.add(approval, key, CHROME_ORIGIN, BrowserSuite.SIGNED, pin) { it }
        val original = assertNotNull(fixture.vaultPairings.records()).single()
        val resumed = BrowserPairings(fixture.store, fixture.vaultAccess, fixture.crypto)
        val found = resumed.find(key, CHROME_ORIGIN, replacement, pin)
        assertEquals(enrolled.id, found?.id)
        resumed.withConfirmedPairing(found, key, CHROME_ORIGIN, replacement, pin) { current, unlocked ->
            assertEquals(true, unlocked)
            assertEquals(enrolled.id, current.id)
        }
        assertEquals(original, fixture.store.readRecords()?.single()?.identity)
        assertEquals(original, fixture.vaultPairings.records()?.single())
    }

    @Test
    fun `a stronger exchange with unchanged keys reconciles the minimum after unlock`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val browser = paired(fixture)
        val key = browser.keyPair.publicKey
        val pairings = BrowserPairings(fixture.store, fixture.vaultAccess, fixture.crypto)
        // Exercise the two existing X25519 identity generations without enabling another wire suite.
        val stronger = BrowserSuite.XX.copy(id = 9, generation = 2, pattern = 5, prefix = "test-only")
        val current = assertNotNull(pairings.find(key, CHROME_ORIGIN, stronger))
        fixture.lock()
        pairings.withConfirmedPairing(current, key, CHROME_ORIGIN, stronger) { _, unlocked ->
            assertEquals(false, unlocked)
        }
        assertEquals(2, fixture.store.readRecords()?.single()?.identity?.minimumSecurityGeneration)
        assertEquals("not_supported", fixture.connect(browser.keyPair).hello().string("error"))
        fixture.unlock()
        suspend fun checkAccess() = pairings.confirmationError(
            current.id, key, CHROME_ORIGIN, stronger, authorized = true,
        )
        fixture.vaultStorage.failWrites = true
        assertEquals(BrowserError.NOT_ALLOWED, checkAccess())
        assertEquals(1, fixture.vaultPairings.records()?.single()?.minimumSecurityGeneration)
        fixture.vaultStorage.failWrites = false
        assertNull(checkAccess())
        assertEquals(2, fixture.vaultPairings.records()?.single()?.minimumSecurityGeneration)
    }

    @Test
    fun `an existing session checks the published minimum after a failed write`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val key = paired(fixture).keyPair.publicKey
        val pairings = BrowserPairings(fixture.store, fixture.vaultAccess, fixture.crypto)
        val id = assertNotNull(fixture.store.readRecords()).single().pairing.id
        val pending = BrowserPairingIdentity(
            id, Base64.encode(key), CHROME_ORIGIN, BrowserSuite.SIGNED.generation,
            BrowserSigningPin.Pending(Base64.encode(fixture.crypto.seed(32))),
        )
        fixture.lock()
        suspend fun checkAccess() = pairings.confirmationError(id, key, CHROME_ORIGIN, BrowserSuite.XX)
        suspend fun tryUpgrade() = assertFailsWith<IOException> {
            fixture.store.add(pending, "Browser")
        }

        fixture.storage.failWrites = true
        tryUpgrade()
        assertNull(checkAccess())

        fixture.storage.failWrites = false
        fixture.storage.failAfterWrites = true
        fixture.storage.failReads = true
        tryUpgrade()
        assertEquals(BrowserError.NOT_ALLOWED, checkAccess())
        fixture.storage.failReads = false
        assertEquals(BrowserError.NOT_SUPPORTED, checkAccess())
    }

    @Test
    fun `a non-string outside preference cannot replace or prune pairings`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val original = paired(fixture)
        val setting = fixture.pairingSettings.getString("pairings", "")
        val saved = setting.first()
        val records = assertNotNull(fixture.vaultPairings.records())
        val id = records.single().id
        fixture.pairingSettings.getInt("pairings", 0).setAndCommit(42).bind()
        assertNull(fixture.store.readRecords())
        assertNull(fixture.store.records.first())
        assertNull(original.receive())
        val client = fixture.connect(original.keyPair)
        assertEquals("update_required", client.hello().string("error"))
        assertNull(fixture.store.add(records.single(), "Browser"))
        val error = assertFailsWith<BrowserRequestException> { fixture.service.removePairing(id) }
        assertEquals(BrowserError.UPDATE_REQUIRED, error.code)
        assertEquals(42, fixture.pairingSettings.getAll().bind()["pairings"])
        assertEquals(records, fixture.vaultPairings.records())
        setting.setAndCommit(saved).bind()
        assertEquals(true, client.hello(2).bool("paired"))
    }

    @Test
    fun `only an absent outside preference starts with an empty list`() = browserTest { scope ->
        val storage = MemoryJsonStore()
        storage.write(storage.read().bind().putting("pairings", null)).bind()
        val fixture = BrowserFixture(scope, storage = storage)
        assertNull(fixture.store.readRecords())
        assertNull(fixture.store.records.first())
        val setting = fixture.pairingSettings.getString("pairings", "")
        setting.setAndCommit("").bind()
        assertNull(fixture.store.readRecords())
        setting.deleteAndCommit().bind()
        assertEquals(emptyList(), fixture.store.records.first())
    }

    @Test
    fun `both pairing stores enforce versioned security generations`() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        paired(fixture)
        val store = BrowserPairingStore(fixture.pairingSettings, createApplicationJson(), fixture.log)
        val setting = fixture.pairingSettings.getString("pairings", "")
        val value = setting.first()
        val identity = checkNotNull(store.readRecords()).single().identity
        assertEquals(1, identity.minimumSecurityGeneration)
        val vaultSetting = fixture.vaultSettings.getString("browser_extension.pairings", "")
        val vaultValue = vaultSetting.first()
        assertEquals(1, fixture.vaultPairings.records()?.single()?.minimumSecurityGeneration)
        setting.setAndCommit("""{"pairings":null}""").bind()
        assertNull(store.readRecords())
        setting.setAndCommit(value.replace(identity.publicKey, "invalid")).bind()
        assertNull(store.readRecords())
        for (generation in listOf("null", "0", "999", "\"2\"", "false", "2")) {
            val policy = """"minimumSecurityGeneration":$generation"""
            fun upgraded(json: String) = json.replace(""""schemaVersion":1""", """"schemaVersion":2""")
                .replace(""""minimumSecurityGeneration":1""", policy)
            setting.setAndCommit(upgraded(value)).bind()
            vaultSetting.setAndCommit(upgraded(vaultValue)).bind()
            val expected = 2.takeIf { generation == "2" }
            assertEquals(expected, store.readRecords()?.single()?.identity?.minimumSecurityGeneration)
            assertEquals(expected, fixture.vaultPairings.records()?.single()?.minimumSecurityGeneration)
        }
        for (policy in listOf("null", "\"false\"", "\"true\"", "0")) {
            val prefix = """[{"hybridRequired":$policy,"""
            setting.setAndCommit(value.replaceFirst("[{", prefix)).bind()
            vaultSetting.setAndCommit(vaultValue.replaceFirst("[{", prefix)).bind()
            assertNull(store.readRecords(), "Outside policy $policy")
            assertNull(fixture.vaultPairings.records(), "Vault policy $policy")
        }
    }
}

/** Simulate the records from a generation-2 development build, without opening that suite. */
internal suspend fun BrowserFixture.restoreRetiredPairing() {
    val outside = pairingSettings.getString("pairings", "")
    val older = outside.first().replace(""""schemaVersion":1""", """"schemaVersion":2""")
        .replace(""""minimumSecurityGeneration":1""", """"minimumSecurityGeneration":2""")
    outside.setAndCommit(older).bind()
    vaultPairings.update { records ->
        records.map { it.copy(minimumSecurityGeneration = BrowserSuite.RETIRED_GENERATION) }
    }
}
