package com.artemchep.keyguard.common.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager

/**
 * Deletes items for good. An item of a native account is never deleted by [invoke]: only
 * an approved purge deletes it.
 */
interface RemoveCipherById : (
    Set<String>,
) -> IO<Unit> {
    val signedPurge: Approvals? get() = null

    interface Approvals {
        val manager: NativeApprovalStoreManager?
        fun singleAccount(ids: Set<String>): IO<String?>
        fun purgeApproved(reads: Map<String, Long>, approval: NativeApproval): IO<Unit>
    }

    /** Which items require a signed purge. */
    fun nativeOf(
        cipherIds: Set<String>,
    ): IO<Set<String>>

    /**
     * Deletes the items of native accounts the user saw for good, with the app [password]:
     * [reads] maps each item's id to the revision of the row the screen read (`DSecret.revision`).
     * A wrong password deletes nothing, and so does a row written since or gone.
     */
    fun purge(
        reads: Map<String, Long>,
        password: String,
    ): IO<Unit>
}
