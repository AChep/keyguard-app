package com.artemchep.keyguard.feature.qr

import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.MasterSession
import com.artemchep.keyguard.common.service.browser.BrowserFixture
import com.artemchep.keyguard.common.service.browser.browserTest
import com.artemchep.keyguard.common.service.googleauthenticator.impl.OtpMigrationServiceImpl
import com.artemchep.keyguard.common.service.googleauthenticator.util.OtpMigrationParser
import com.artemchep.keyguard.common.service.text.impl.Base32ServiceImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.ChangeCipherTotpById
import com.artemchep.keyguard.common.usecase.CommitImportPlan
import com.artemchep.keyguard.common.usecase.CommitImportPlanRequest
import com.artemchep.keyguard.common.usecase.CommitImportPlanResult
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetVaultSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val URI = "otpauth://totp/Example:alice?secret=JBSWY3DP&digits=8&period=45"

class ScanAuthenticatorTest {
    @Test
    fun multiAccountCodeWaitsForAnExplicitChoiceAndKeepsUnselectedKeys() = browserTest { scope ->
        val f = Fixture(scope)
        // Two synthetic entries, from the first code of a two-code export.
        val payload = "CiIKCgEBAQEBAQEBAQESBWFsaWNlGgdFeGFtcGxlIAEoATACCiAKCgICAgICAg" +
            "ICAgISA2JvYhoHRXhhbXBsZSABKAEwAhgC"
        val scan = f.start("otpauth-migration://offline?data=$payload")
        val keys = scan.await(AuthenticatorStep.KEYS)
        assertTrue(keys.partial)
        assertEquals(listOf("alice", "bob"), keys.rows.map { it.detail })
        keys.submit(1, "")
        scan.await(AuthenticatorStep.TARGET).submit(0, "")
        scan.await(AuthenticatorStep.CONFIRM).submit(0, "")
        assertEquals("alice", scan.await(AuthenticatorStep.KEYS).rows.single().detail)
        assertEquals("bob", f.created.single().plan.items.single().request.login.username)
    }

    @Test
    fun staleChoicesAndCancelledConfirmationsNeverWrite() = browserTest { scope ->
        val f = Fixture(scope)
        f.vault.login("ok", name = "Example", totp = "OLD", reprompt = true)
        f.vault.login("other", accountId = "missing")
        val scan = f.start()
        val target = scan.await(AuthenticatorStep.TARGET)
        assertEquals(2, target.rows.size)
        assertTrue(target.rows.first().suggested)
        target.submit(0, "")
        val confirm = scan.await(AuthenticatorStep.CONFIRM)
        assertTrue(confirm.rows.single().replaces)
        assertTrue(confirm.rows.single().reprompt)
        confirm.submit(ScanAuthenticator.BACK, "")
        val retry = scan.await(AuthenticatorStep.TARGET)
        confirm.submit(0, "correct")
        assertTrue(f.changes.isEmpty())
        retry.submit(0, "")
        scan.await(AuthenticatorStep.CONFIRM).submit(0, "correct")
        scan.await(AuthenticatorStep.SAVED)
        val request = f.changes.single().getValue("ok")
        assertEquals("OLD", request.expectedTotp)
        assertEquals(URI, request.totp)
    }

    @Test
    fun requiresAllCollectionsToRemainWritableThroughConfirmation() = browserTest { scope ->
        val f = Fixture(scope)
        val item = f.vault.login("ok", name = "Example")
        val collection = DCollection(
            id = "team",
            externalId = null,
            organizationId = null,
            accountId = item.accountId,
            revisionDate = item.revisionDate,
            name = "Team",
            readOnly = false,
            hidePasswords = false,
        )
        f.vault.collections.value = listOf(collection)
        f.vault.ciphers.value = listOf(
            item.copy(collectionIds = setOf("team")),
            item.copy(id = "missing", collectionIds = setOf("team", "missing")),
            item.copy(id = "deleted", deletedDate = item.revisionDate),
            item.copy(id = "archived", archivedDate = item.revisionDate),
        )
        val scan = f.start()
        val target = scan.await(AuthenticatorStep.TARGET)
        assertEquals(1, target.rows.count { !it.create })
        target.submit(0, "")
        val confirm = scan.await(AuthenticatorStep.CONFIRM)
        f.vault.collections.value = listOf(collection.copy(readOnly = true))
        confirm.submit(0, "")
        scan.await(AuthenticatorStep.FAILED)
        assertTrue(f.changes.isEmpty())
    }

    @Test
    fun rechecksPasswordVisibilityAndLockBeforeUpdating() = browserTest { scope ->
        for (cause in listOf("password", "hidden", "locked", "changed", "readOnly")) {
            val f = Fixture(scope)
            val item = f.vault.login("ok", name = "Example", reprompt = true)
            val scan = f.start()
            scan.await(AuthenticatorStep.TARGET).submit(0, "")
            val confirm = scan.await(AuthenticatorStep.CONFIRM)
            when (cause) {
                "hidden" -> f.vault.profiles.value = f.vault.profiles.value.map { it.copy(hidden = true) }

                "locked" -> f.vault.session.value = MasterSession.Empty()

                "changed" -> {
                    val updated = item.copy(login = item.login?.copy(totpUnsupported = "OTHER"))
                    f.vault.ciphers.value = listOf(updated)
                }

                "readOnly" -> f.vault.canWrite.value = false
            }
            confirm.submit(0, if (cause == "password") "wrong" else "correct")
            scan.await(AuthenticatorStep.FAILED)
            assertTrue(f.changes.isEmpty())
        }
    }

    @Test
    fun createsOnlyAfterConfirmationAndKeepsTheWholeUri() = browserTest { scope ->
        val f = Fixture(scope)
        val scan = f.start()
        val choice = scan.await(AuthenticatorStep.TARGET)
        assertTrue(choice.rows.single().create)
        choice.submit(0, "")
        val confirm = scan.await(AuthenticatorStep.CONFIRM)
        assertFalse(confirm.rows.single().replaces)
        assertTrue(f.created.isEmpty())
        confirm.submit(0, "")
        confirm.submit(0, "")
        scan.await(AuthenticatorStep.SAVED)
        val request = f.created.single().plan.items.single().request
        assertEquals("alice", request.login.username)
        assertEquals(URI, request.login.totp)
    }

    private suspend fun ScanAuthenticator.await(step: AuthenticatorStep) = state.first { it.step == step }

    @Test
    fun aNewLoginGoesToTheSelectedSharedCollection() = browserTest { scope ->
        val f = Fixture(scope)
        val item = f.vault.login("stub")
        f.vault.ciphers.value = emptyList()
        val team = DCollection(
            id = "team",
            externalId = null,
            organizationId = "org",
            accountId = item.accountId,
            revisionDate = item.revisionDate,
            name = "Team",
            readOnly = false,
            hidePasswords = false,
        )
        f.destinations = mapOf(item.accountId to listOf(team, team.copy(id = "home", name = "Home")))
        val scan = f.start()
        val choice = scan.await(AuthenticatorStep.TARGET)
        assertEquals(listOf("Home", "Team"), choice.rows.map { it.detail })
        choice.submit(1, "")
        scan.await(AuthenticatorStep.CONFIRM).submit(0, "")
        scan.await(AuthenticatorStep.SAVED)
        assertEquals("team", f.created.single().collectionId)
    }

    private class Fixture(val scope: CoroutineScope) {
        var destinations = emptyMap<String, List<DCollection>>()
        val vault = BrowserFixture(scope)
        val changes = mutableListOf<Map<String, ChangeCipherTotpById.Request>>()
        val created = mutableListOf<CommitImportPlanRequest>()

        fun start(uri: String = URI) = with(checkNotNull(vault.vaultAccess.dependencies())) {
            ScanAuthenticator(
                scope,
                VaultQrScan.read(uri, live = true, VaultQrCapabilities(webSharing = false, passkeys = false)),
                "Authenticator",
                object : GetVaultSession {
                    override val valueOrNull get() = vault.session.value
                    override fun invoke() = vault.session
                },
                OtpMigrationServiceImpl(Base32ServiceImpl(), OtpMigrationParser(Base64ServiceImpl())),
                object : ConfirmAccessByPasswordUseCase {
                    override fun invoke(password: String) = ioEffect { password == "correct" }
                },
                AuthenticatorVault(
                    getProfiles,
                    getCiphers,
                    getCollections,
                    getCanWrite,
                    object : CommitImportPlan {
                        override suspend fun destinations(accountIds: Set<String>) = destinations

                        override fun invoke(request: CommitImportPlanRequest) = ioEffect {
                            created.add(request)
                            CommitImportPlanResult(1, 0)
                        }
                    },
                    object : ChangeCipherTotpById {
                        override fun invoke(request: Map<String, ChangeCipherTotpById.Request>) = ioEffect {
                            changes.add(request)
                            request.keys
                        }
                    },
                ),
            )
        }
    }
}
