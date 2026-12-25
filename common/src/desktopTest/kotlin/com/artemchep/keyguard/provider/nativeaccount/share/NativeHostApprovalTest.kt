package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.TestApprovalStore
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativePromptResult
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The approval of what the host does to who reads a collection: the app password, or a device's
 * approval, which opens the seed only for the one decision it was given for, and once.
 */
class NativeHostApprovalTest {
    @Test
    fun `an approval of one change of access signs no other`() = runBlocking {
        val cast = cast(passwordHost(PASSWORD))
        settleRecorded(cast.devices)
        val host = cast.h1.host()
        val approvals = Approvals(cast.h1)
        val lower = NativeAccessChange(cast.family, cast.ann, GrantLevel.View)
        val end = lower.copy(level = null)
        val marks = listOf(lower, end).associateWith { cast.h1.accessPreview(it).mark }
        val before = cast.h1.statementCount()

        val ofEnd = approvals.approve(NativeSigningAction.Access(end, marks.getValue(end)))
        assertEquals(PLAN_CHANGED, host.changeAccess(cast.h1.accountId, lower, marks.getValue(lower), ofEnd).bind())
        // Of the same change, seen before something else changed.
        val mixed = approvals.approve(NativeSigningAction.Access(lower, marks.getValue(end)))
        assertEquals(PLAN_CHANGED, host.changeAccess(cast.h1.accountId, lower, marks.getValue(lower), mixed).bind())
        val wrong = NativeApproval.Password("wrong")
        assertEquals(
            NativeHostAnswer.WrongPassword,
            host.changeAccess(cast.h1.accountId, lower, marks.getValue(lower), wrong).bind(),
        )
        assertEquals(before, cast.h1.statementCount())
        assertEquals(0, approvals.store.opened)

        val approval = approvals.approve(NativeSigningAction.Access(lower, marks.getValue(lower)))
        val signed = host.changeAccess(cast.h1.accountId, lower, marks.getValue(lower), approval).bind()
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(signed).statements.size)
        assertEquals(1, approvals.store.opened)
        assertEquals(AccessLevel.View, cast.h1.state().accessOf(cast.ann, cast.family))
        assertEquals(PLAN_CHANGED, host.changeAccess(cast.h1.accountId, lower, marks.getValue(lower), approval).bind())

        val mark = cast.h1.accessPreview(end).mark
        val password = NativeApproval.Password(PASSWORD)
        assertIs<NativeHostAnswer.Signed>(host.changeAccess(cast.h1.accountId, end, mark, password).bind())
        assertNull(cast.h1.state().accessOf(cast.ann, cast.family))
        cast.h1.checkAgainstRebuild()
    }

    @Test
    fun `an approval to delete one collection deletes no other`() = runBlocking {
        val cast = cast(passwordHost(PASSWORD))
        settleRecorded(cast.devices)
        val host = cast.h1.host()
        val id = cast.h1.accountId
        val approvals = Approvals(cast.h1)
        val family = cast.h1.deletePreview(cast.family).mark
        val work = cast.h1.deletePreview(cast.work).mark
        val ofWork = approvals.approve(NativeSigningAction.DeleteCollection(cast.work, work))
        assertEquals(PLAN_CHANGED, host.deleteCollection(id, cast.family, family, ofWork).bind())
        val wrong = NativeApproval.Password("wrong")
        assertEquals(NativeHostAnswer.WrongPassword, host.deleteCollection(id, cast.family, family, wrong).bind())
        assertEquals(0, approvals.store.opened)
        assertEquals(setOf(cast.family, cast.work), cast.h1.state().collections)

        val approval = approvals.approve(NativeSigningAction.DeleteCollection(cast.family, family))
        assertIs<NativeHostAnswer.Signed>(host.deleteCollection(id, cast.family, family, approval).bind())
        assertEquals(setOf(cast.work), cast.h1.state().collections)
        val password = NativeApproval.Password(PASSWORD)
        assertIs<NativeHostAnswer.Signed>(host.deleteCollection(id, cast.work, work, password).bind())
        assertTrue(cast.h1.state().collections.isEmpty())
        cast.h1.checkAgainstRebuild()
    }

    @Test
    fun `an approval to share one collection with some guests shares nothing else`() = runBlocking {
        val cast = cast(passwordHost(PASSWORD))
        settleRecorded(cast.devices)
        val host = cast.h1.host()
        val approvals = Approvals(cast.h1)
        val subject = NativeSharingSubject.Collection(cast.work)
        val options = checkNotNull(host.sharingOptions(cast.h1.accountId, subject).bind())
        val both = options.plan(null, mapOf(cast.ann to GrantLevel.Edit, cast.ben to GrantLevel.View))
        val one = options.plan(null, mapOf(cast.ben to GrantLevel.View))
        assertEquals(PLAN_CHANGED, host.share(both, approvals.approve(NativeSigningAction.Share(one))).bind())
        assertEquals(NativeHostAnswer.WrongPassword, host.share(both, NativeApproval.Password("wrong")).bind())
        assertEquals(0, approvals.store.opened)
        val signed = host.share(both, approvals.approve(NativeSigningAction.Share(both))).bind()
        assertEquals(2, assertIs<NativeHostAnswer.Signed>(signed).statements.size)
        assertEquals(AccessLevel.Edit, cast.h1.state().accessOf(cast.ann, cast.work))
        assertEquals(AccessLevel.View, cast.h1.state().accessOf(cast.ben, cast.work))
        // Ben is on it now, so the smaller plan is not what the host saw any more.
        assertEquals(PLAN_CHANGED, host.share(one, NativeApproval.Password(PASSWORD)).bind())
    }

    // ------------------------------------------------------------------------ support

    private fun SyncDevice.statementCount(): Int =
        rows("SELECT count(*) FROM nativeStatement WHERE accountId = ?", 1).single().toInt()

    /** Device approvals of [device]'s account, enrolled with [PASSWORD]. */
    private class Approvals(private val device: SyncDevice) {
        val store = TestApprovalStore()
        private val db = device.manager
        private val manager = NativeApprovalStoreManager(
            db,
            NativeAccountPeople(db, testNativeCrypto),
            NativeKeyWrapping(NoNativeHardwareKey()),
            object : ConfirmAccessByPasswordUseCase {
                override fun invoke(password: String) = ioEffect { password == PASSWORD }
            },
            store,
            NativeAccountCleanup(db, FileServiceImpl(), NoNativeHardwareKey(), testNativeBlobStore(db), store),
        )

        init {
            assertTrue(runBlocking { manager.enroll(device.accountId, PASSWORD, LeContext(), "Enable") })
        }

        suspend fun approve(action: NativeSigningAction): NativeApproval {
            val result = manager.authorize(device.accountId, LeContext(), "Approve", action)
            return assertIs<NativePromptResult.Approved<NativeApproval>>(result).value
        }
    }

    private companion object {
        const val PASSWORD = "app password"
        val PLAN_CHANGED = NativeHostAnswer.PlanChanged
    }
}
