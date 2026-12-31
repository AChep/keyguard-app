package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.answerPassword
import com.artemchep.keyguard.feature.auth.nativeaccount.requestNativeApproval
import com.artemchep.keyguard.feature.auth.nativeaccount.requestPairApproval
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.InvalidNativeBinding
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeAccountRewrapper
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStore
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeBinding
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKitShowAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeOpenedSecret
import com.artemchep.keyguard.provider.nativeaccount.keys.NativePromptResult
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeUnseal
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWaitingKit
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

internal abstract class NativeApprovalFixture {
    protected val account = newTestNativeAccount(password = "old")
    protected val id = account.accountId
    protected val action = NativeSigningAction.Pair()
    protected val db = SerializedTestDatabaseManager(account.database)
    protected val wrapping = NativeKeyWrapping(NoNativeHardwareKey())
    protected val rewrapper = NativeAccountRewrapper(wrapping)
    protected val store = TestApprovalStore()
    protected val cleanup =
        NativeAccountCleanup(db, FileServiceImpl(), NoNativeHardwareKey(), testNativeBlobStore(db), store)
    protected var password = "old"
    protected val manager = NativeApprovalStoreManager(
        db,
        NativeAccountPeople(db, testNativeCrypto),
        wrapping,
        object : ConfirmAccessByPasswordUseCase {
            override fun invoke(password: String) = ioEffect { password == this@NativeApprovalFixture.password }
        },
        store,
        cleanup,
    )

    protected suspend fun enroll() = manager.enroll(id, password, LeContext(), "Enable")
    protected fun token() = checkNotNull(account.database.nativeAccountToken(id))
}

internal class NativeApprovalDialogTest : NativeApprovalFixture() {
    private suspend fun NativeFakeScreen.request() = create().requestNativeApproval(
        accountId = id,
        manager = manager,
        factory = ConfirmationRouteFactoryDefault,
        title = "Invite a person",
        action = action,
        icon = {},
        subtitle = "Ann",
    )

    @Test
    fun `reviewed pairing goes directly to biometrics and cancelling never asks for a password`() = runBlocking {
        assertTrue(enroll())
        val screen = NativeFakeScreen()
        try {
            val approval = assertIs<NativeApproval.Device>(screen.request())
            assertNotNull(approval.open(token(), wrapping, action)).close()
            store.cancel = true
            assertNull(screen.request())
            assertEquals(2, store.prompts)
            assertEquals("Ann", store.lastSubtitle)
            assertEquals(1, store.opened)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `choosing the app password is distinct from cancellation and keeps biometrics enabled`() = runBlocking {
        assertTrue(enroll())
        store.usePassword = true
        val screen = NativeFakeScreen()
        try {
            screen.answers += { args ->
                assertEquals("Invite a person", args.title)
                assertEquals("Ann", args.subtitle)
                args.answerPassword(password)
            }
            val approval = assertIs<NativeApproval.Password>(screen.request())
            assertNotNull(approval.open(token(), wrapping, action)).close()
            assertTrue(manager.enabled(id))
            assertEquals(1, store.prompts)
            assertEquals(0, store.opened)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `an unavailable biometric method uses the password without prompting twice`() = runBlocking {
        assertTrue(enroll())
        store.available = false
        val screen = NativeFakeScreen()
        try {
            screen.answers += { it.answerPassword(password) }
            assertIs<NativeApproval.Password>(screen.request())
            assertEquals(0, store.prompts)
        } finally {
            screen.scope.cancel()
        }
    }

    private suspend fun NativeFakeScreen.requestPair(invitee: String?) = create().requestPairApproval(
        accountId = id,
        invitee = invitee,
        vaultName = "Work",
        manager = manager,
        factory = ConfirmationRouteFactoryDefault,
        action = action,
        retry = false,
    )

    @Test
    fun `the system prompt names the vault a device is added to, or the person invited`() = runBlocking {
        assertTrue(enroll())
        val screen = NativeFakeScreen()
        try {
            assertIs<NativeApproval.Device>(screen.requestPair(invitee = null))
            assertEquals("Work", store.lastSubtitle)
            assertIs<NativeApproval.Device>(screen.requestPair(invitee = "Ann"))
            assertEquals("Ann", store.lastSubtitle)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `the password dialog says what an added device gets, and why the system prompt did not work`() = runBlocking {
        assertTrue(enroll())
        val screen = NativeFakeScreen()
        var asked: ConfirmationRoute.Args? = null

        suspend fun ask(invitee: String?): ConfirmationRoute.Args {
            screen.answers += { args ->
                asked = args
                args.answerPassword(password)
            }
            assertIs<NativeApproval.Password>(screen.requestPair(invitee))
            return checkNotNull(asked)
        }
        try {
            store.usePassword = true
            val device = ask(invitee = null)
            assertEquals("native_pair_add_title", device.title)
            assertEquals("Work", device.subtitle)
            assertEquals("native_pair_access_warning:Work", device.message)
            val person = ask(invitee = "Ann")
            assertEquals("native_pair_invite_title", person.title)
            assertEquals("Ann", person.subtitle)
            assertNull(person.message)

            store.invalid = true
            val lines = assertNotNull(ask(invitee = null).message).split("\n\n")
            assertEquals(2, lines.size)
            assertEquals("native_pair_access_warning:Work", lines.last())
        } finally {
            screen.scope.cancel()
        }
    }
}

internal class NativeApprovalTest : NativeApprovalFixture() {
    private suspend fun approve(command: NativeSigningAction = action) =
        when (val result = manager.authorize(id, LeContext(), "Approve", command)) {
            is NativePromptResult.Approved -> result.value
            NativePromptResult.Cancelled -> null
            NativePromptResult.UsePassword -> error("No password requested")
        }

    @Test
    fun `a biometric purge signs only the reviewed revision and uses one fresh authorization`() = runBlocking {
        val note = noteRow("Family")
        account.add(note)
        val host = NativeHostStatements(
            db,
            testNativeCrypto,
            wrapping,
            Clock.System,
            testNativeBlobStore(db),
            NativeSessions(db, testNativeCrypto, Clock.System),
            manager,
        )
        assertTrue(enroll())
        val read = account.read(note.cipherId)
        val command = NativeSigningAction.Purge(mapOf(read.id to read.revision))
        val other = assertNotNull(approve())
        assertEquals(NativeHostAnswer.PlanChanged, host.purgeApproved(id, listOf(read), other).bind())
        assertNotNull(account.cipher(note.cipherId))
        val approval = assertNotNull(approve(command))
        assertIs<NativeHostAnswer.Signed>(host.purgeApproved(id, listOf(read), approval).bind())
        assertNull(account.cipher(note.cipherId))
        assertEquals(1, store.opened)
    }

    @Test
    fun `an approval opens only once and is lost on a password change but enrollment survives`() = runBlocking {
        assertTrue(enroll())
        val first = assertNotNull(approve())
        assertEquals(0, store.opened)
        assertNotNull(first.open(token(), wrapping, action)).use {
            assertContentEquals(account.draft.secrets.personSigningSeed, it.secret)
        }
        assertNull(first.open(token(), wrapping, action))
        val late = assertNotNull(approve())
        rewrapper.stage(db, rewrapper.prepare(db, "old", "new"), "a", "b")
        assertNull(approve())
        rewrapper.resolve(db) { "b" }
        assertNull(late.open(token(), wrapping, action))
        assertTrue(manager.enabled(id))
        assertNotNull(approve()?.open(token(), wrapping, action)).close()
        assertEquals(2, store.opened)
    }

    @Test
    fun `cancel keeps the binding and invalidation retires it even if deletion needs retry`() = runBlocking {
        assertTrue(enroll())
        val late = assertNotNull(approve())
        store.cancel = true
        assertNull(approve())
        assertTrue(manager.enabled(id))
        store.cancel = false
        store.invalid = true
        store.canDelete = false
        assertFailsWith<InvalidNativeBinding> { approve() }
        assertNull(token().approvalId)
        assertNull(late.open(token(), wrapping, action))
        assertTrue(cleanup.isFinished(account.database, token().account))
        assertTrue(store.keys.isNotEmpty())
        store.canDelete = true
        cleanup.finish().bind()
        assertTrue(store.keys.isEmpty())
        assertNotNull(wrapping.openSigningSeed(token(), "old")).close()
    }

    @Test
    fun `the wrong operation and a closed vault reject a prompt without touching the seed`() = runBlocking {
        assertTrue(enroll())
        val wrong = assertNotNull(approve())
        assertNull(wrong.open(token(), wrapping, NativeSigningAction.Pair()))
        assertNull(wrong.open(token(), wrapping, action))
        val late = assertNotNull(approve())
        manager.close()
        assertNull(late.open(token(), wrapping, action))
        assertNull(approve())
        assertEquals(0, store.opened)
    }

    @Test
    fun `turning off approvals during setup prevents a late activation`() = runBlocking {
        store.duringSetup = { manager.disable() }
        assertFalse(enroll())
        assertNull(token().approvalId)
        assertTrue(store.keys.isEmpty())
    }

    @Test
    fun `failed setup cleans an abandoned key and disabling all cancels a late callback`() = runBlocking {
        store.cancel = true
        assertFalse(enroll())
        assertTrue(store.keys.isEmpty())
        store.cancel = false
        assertTrue(enroll())
        val late = assertNotNull(approve())
        manager.disable()
        assertNull(late.open(token(), wrapping, action))
        assertTrue(store.keys.isEmpty())
    }

    @Test
    fun `flags alone stage and commit and discarding a code clears both versions of its flag`() = runBlocking {
        assertTrue(enroll())
        val prepared = rewrapper.prepare(db, "wrong", "new")
        rewrapper.stage(db, prepared, "a", "b")
        assertTrue(token().repair.isEmpty())
        assertEquals(Secret.entries.toSet(), token().pendingRewrap?.repair)
        rewrapper.resolve(db) { "a" }
        assertTrue(token().repair.isEmpty())
        rewrapper.stage(db, prepared, "a", "b")
        val kit = NativeWaitingKit(db, testNativeCrypto, wrapping, Clock.System)
        assertTrue(kit.done(id, saved = false))
        rewrapper.resolve(db) { "b" }
        password = "new"
        assertNull(token().kitCode)
        assertNull(token().approvalId)
        assertEquals(setOf(Secret.SigningSeed), token().repair)
        assertFalse(manager.repair(id, "wrong", "old"))
        assertFalse(manager.repair(id, "new", "wrong"))
        assertTrue(manager.repair(id, "new", "old"))
        assertTrue(token().repair.isEmpty())
        assertNull(token().kitCode)
        assertNotNull(wrapping.openSigningSeed(token(), "new")).close()
    }

    @Test
    fun `a stale recovery code does not invalidate a healthy signing binding`() = runBlocking {
        assertTrue(enroll())
        val original = token()
        val another = checkNotNull(wrapping.rewrap(original, "old", "another"))
        account.database.accountQueries.insert(original.copy(kitCode = another.kitCode), id)
        rewrapper.stage(db, rewrapper.prepare(db, "old", "new"), "a", "b")
        rewrapper.resolve(db) { "b" }
        password = "new"
        val seed = token().signingSeed
        assertEquals(setOf(Secret.RecoveryCode), token().repair)
        val kit = NativeWaitingKit(db, testNativeCrypto, wrapping, Clock.System)
        assertEquals(NativeKitShowAnswer.NeedsRepair, kit.show(id, "another"))
        assertTrue(manager.enabled(id))
        assertTrue(manager.repair(id, "new", "another"))
        assertEquals(seed, token().signingSeed)
        assertTrue(token().repair.isEmpty())
    }
}

internal class TestApprovalStore : NativeApprovalStore {
    val keys = mutableMapOf<String, ByteArray>()
    var duringSetup: suspend () -> Unit = {}
    var canDelete = true
    var usePassword = false
    var cancel = false
    var prompts = 0
    var lastSubtitle: String? = null
    var invalid = false
    var opened = 0

    var available = true

    override fun available() = available

    override suspend fun enroll(
        context: LeContext,
        title: String,
        binding: NativeBinding,
        seed: ByteArray,
    ): Boolean {
        keys[binding.id] = seed.copyOf()
        duringSetup()
        return !cancel
    }

    override suspend fun authorize(
        context: LeContext,
        title: String,
        subtitle: String?,
        binding: NativeBinding,
    ): NativePromptResult<NativeUnseal> {
        prompts++
        lastSubtitle = subtitle
        return when {
            invalid -> throw InvalidNativeBinding()

            cancel -> NativePromptResult.Cancelled

            usePassword -> NativePromptResult.UsePassword

            else -> NativePromptResult.Approved(
                NativeUnseal {
                    opened++
                    NativeOpenedSecret(keys.getValue(binding.id).copyOf())
                },
            )
        }
    }

    override fun delete(id: String): Boolean {
        if (canDelete) keys.remove(id)?.fill(0)
        return canDelete
    }
}
