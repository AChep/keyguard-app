package com.artemchep.keyguard.apple.vault

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.KeyguardRuntime
import com.artemchep.keyguard.common.model.VaultState
import com.artemchep.keyguard.common.usecase.UnlockUseCase
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.job
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.WeakReference
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalNativeApi::class, NativeRuntimeApi::class)
class ListSessionObserversTest {
    @Test
    fun stackedListsReleaseCancelledHandlesBeforeTheEntryCloses() {
        val ctx = CoreContext(KeyguardRuntime.AUTOFILL)
        val unlock = object : UnlockUseCase {
            override fun invoke() = emptyFlow<VaultState>()
        }
        ctx.koin.declare<UnlockUseCase>(unlock)
        assertSame(unlock, ctx.unlockUseCase)
        val vault = VaultListSession(ctx, VaultRoute.Args(), "test", null) { _, _, _ -> }
        val duplicates = DuplicatesSession(ctx, null, null)
        try {
            val retired = List(3) { visit(vault, duplicates) }.flatten()
            // The handle owns the job. Both sessions must be able to release it while still open.
            GC.collect()
            retired.forEach { assertNull(it.get()) }

            // Closing the entry must also cancel observations Swift did not cancel.
            val parent = ctx.backgroundScope.coroutineContext.job
            vault.observeListDelta {}
            duplicates.observeListDelta {}
            vault.close()
            val siblingStillObserving = parent.children.any { session ->
                session.isActive && session.children.any { it.isActive }
            }
            assertTrue(siblingStillObserving)
            duplicates.close()
            assertFalse(parent.children.any { it.isActive })
            assertTrue(parent.isActive)
        } finally {
            vault.close()
            duplicates.close()
            ctx.scope.cancel()
            ctx.koin.close()
        }
    }

    private fun visit(
        vault: VaultListSession,
        duplicates: DuplicatesSession,
    ): List<WeakReference<KeyguardCancellable>> = listOf(
        vault.observeListDelta {},
        vault.observeHeader {},
        vault.observeFilterCatalog {},
        vault.observeFilterState {},
        vault.observeSort {},
        vault.observeToolbar {},
        vault.observeSelection {},
        vault.observeTotp {},
        duplicates.observeListDelta {},
        duplicates.observeSelection {},
    ).map { handle ->
        handle.cancel()
        WeakReference(handle)
    }
}
