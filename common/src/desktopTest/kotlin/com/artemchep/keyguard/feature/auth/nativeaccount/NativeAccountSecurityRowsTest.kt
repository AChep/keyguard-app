package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.activity.NativeActivityRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.verify.NativeAccountVerifyRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.provider.nativeaccount.pairing.showingDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The security rows of a native account on the account's screen: the vault's fingerprint, how
 * the keys are locked, and the recovery kit. The toolbar offers recovery help. Check what
 * each says, and where each leads.
 */
class NativeAccountSecurityRowsTest {
    @Test
    fun `a shareable host lists the fingerprint, the keys, the kit not saved yet, and keeps help in the toolbar`() =
        runBlocking {
            val small = smallShare()
            val host = small.host
            withScreen { screen ->
                val items = screen.items(host)
                val security = items.security
                assertEquals("native_help_recover", items.helpRecover?.id)
                assertEquals(
                    listOf("native_fingerprint", "native_key_protection", "native_kit", "native_activity"),
                    security.map { it.id },
                )

                // The first three groups, and the screen to compare all of them.
                val fingerprint = assertNotNull(host.fingerprints().fingerprint(host.accountId).first())
                val row = security.action("native_fingerprint")
                assertEquals("fingerprint", row.title)
                val digits = fingerprint.groups.take(3).joinToString(" ")
                assertEquals("native_fingerprint_short:\u2066$digits\u2069", row.text)
                assertNotNull(row.leading)
                assertNotNull(row.onClick).invoke()
                assertEquals(listOf<Any>(NativeAccountVerifyRoute(host.accountId)), screen.routes.toList())

                // A code waits: not saved yet, as a warning, and it opens the code.
                val kit = security.action("native_kit")
                assertEquals("native_recovery_code_title", kit.title)
                assertNull(kit.text)
                assertEquals(
                    VaultViewItem.Action.Badge(text = "native_recovery_code_not_saved", score = 0.5f),
                    kit.badge,
                )
                assertNotNull(kit.onClick)

                assertNotNull(security.action("native_activity").onClick).invoke()
                assertEquals(NativeActivityRoute(host.accountId), screen.routes.last())
            }
        }

    @Test
    fun `a private vault shows its fingerprint and keys, and no kit though a code waits`() = runBlocking {
        val a = firstDevice("A")
        assertTrue(a.kit().waits(a.accountId).first(), "A code waits.")
        withScreen { screen ->
            val items = screen.items(a)
            assertNull(items.helpRecover)
            assertEquals(
                listOf("native_fingerprint", "native_key_protection", "native_activity"),
                items.security.map { it.id },
            )
        }
    }

    @Test
    fun `how the keys are locked is read off the seed's wrapping, with the secure hardware where it has one`() =
        runBlocking {
            val a = firstDevice("A")
            val token = a.storedToken()
            val seed = NativeAccountToken.WrappedSecret(
                salt = "",
                memoryKib = 64 * 1024,
                passes = 3,
                lanes = 1,
                wrapped = "",
            )
            withScreen { screen ->
                val password = screen.items(a, token.copy(signingSeed = seed))
                    .security.action("native_key_protection")
                assertEquals("native_key_protection_title", password.title)
                assertEquals("masterkdf_argon2id", password.text)
                assertNotNull(password.onClick).invoke()
                val route = NativeKeyProtectionRoute(
                    accountId = token.id,
                    hardwareBacked = false,
                    memoryKib = seed.memoryKib,
                    passes = seed.passes,
                    lanes = seed.lanes,
                )
                assertEquals(route, screen.routes.single())

                val hardware = screen.items(a, token.copy(signingSeed = seed.copy(hardwareKey = "stored")))
                    .security.action("native_key_protection")
                assertEquals(password.title, hardware.title)
                assertEquals(password.text, hardware.text)
                assertNotNull(hardware.onClick).invoke()
                assertEquals(route.copy(hardwareBacked = true), screen.routes.last())
            }
        }

    @Test
    fun `a kit saved shows when, and one discarded shows nothing`() = runBlocking {
        val saved = showingDevice("S", type = AccountType.Shareable)
        assertTrue(saved.kit().done(saved.accountId, saved = true))
        val savedAt = assertNotNull(saved.storedToken().kitSavedAt)
        val discarded = showingDevice("D", type = AccountType.Shareable)
        assertTrue(discarded.kit().done(discarded.accountId, saved = false))
        assertNull(discarded.storedToken().kitSavedAt)
        withScreen { screen ->
            val row = screen.items(saved).security.action("native_kit")
            assertEquals("native_recovery_code_title", row.title)
            // The day alone, without the time.
            assertEquals("native_recovery_code_saved_on:day $savedAt", row.text)
            assertNull(row.badge)
            assertNull(row.onClick)

            // Saved or discarded, or let go before this was kept: it cannot tell, and says nothing.
            assertNull(screen.items(discarded).security.firstOrNull { it.id == "native_kit" })
        }
    }

    private fun List<VaultViewItem>.action(id: String) = single { it.id == id } as VaultViewItem.Action

    private suspend fun withScreen(block: suspend (NativeFakeScreen) -> Unit) {
        val screen = NativeFakeScreen()
        try {
            block(screen)
            assertEquals(emptyList(), screen.errors.toList())
        } finally {
            screen.scope.cancel()
        }
    }
}
