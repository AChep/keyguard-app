package com.artemchep.keyguard.provider.nativeaccount.keys

import com.artemchep.keyguard.common.model.icon.IconPng
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken.Secret
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeleteMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalMark
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingPlan
import kotlinx.coroutines.sync.Mutex

/** A fresh random reference on each enrollment. The platform authenticates all of this context. */
class NativeBinding(
    val id: String,
    token: NativeAccountToken,
) {
    val context = listOf("keyguard.native.approval.v1", id, token.id, token.account, token.person, token.device)
        .joinToString("/")

    override fun toString() = "NativeBinding"
}

fun interface NativeUnseal {
    /** Finish the one authorized platform operation inside the signing code. */
    fun open(): NativeOpenedSecret?
}

/** Switching to the app password is an explicit choice. Dismissing the prompt cancels. */
sealed interface NativePromptResult<out T> {
    class Approved<T>(val value: T) : NativePromptResult<T>
    data object UsePassword : NativePromptResult<Nothing>
    data object Cancelled : NativePromptResult<Nothing>
}

internal inline fun <T, R> NativePromptResult<T>.mapApproved(transform: (T) -> R): NativePromptResult<R> = when (this) {
    is NativePromptResult.Approved -> NativePromptResult.Approved(transform(value))
    NativePromptResult.UsePassword -> NativePromptResult.UsePassword
    NativePromptResult.Cancelled -> NativePromptResult.Cancelled
}

interface NativeApprovalStore {
    fun available(): Boolean

    suspend fun enroll(
        context: LeContext,
        title: String,
        binding: NativeBinding,
        seed: ByteArray,
    ): Boolean

    /** Missing or unusable bindings raise [InvalidNativeBinding]. */
    suspend fun authorize(
        context: LeContext,
        title: String,
        subtitle: String?,
        binding: NativeBinding,
    ): NativePromptResult<NativeUnseal>

    fun delete(id: String): Boolean

    data object None : NativeApprovalStore {
        override fun available() = false
        override suspend fun enroll(
            context: LeContext,
            title: String,
            binding: NativeBinding,
            seed: ByteArray,
        ) = false
        override suspend fun authorize(
            context: LeContext,
            title: String,
            subtitle: String?,
            binding: NativeBinding,
        ): NativePromptResult<NativeUnseal> = NativePromptResult.Cancelled
        override fun delete(id: String) = false
    }
}

class InvalidNativeBinding : Exception()

expect fun nativeApprovalStore(context: LeContext): NativeApprovalStore

/** One reviewed decision. A pairing uses a fresh identity for each handshake. */
sealed interface NativeSigningAction {
    data class VaultIcon(
        val previousRevision: String?,
        val png: String?,
    ) : NativeSigningAction {
        init {
            require(png == null || IconPng.isValid(png))
        }

        override fun toString() = "VaultIcon(redacted)"
    }

    data class Share(val plan: NativeSharingPlan) : NativeSigningAction
    data class Rename(
        val person: Id,
        val previousNameId: Id,
        val name: String,
    ) : NativeSigningAction {
        override fun toString() = "Rename"
    }
    data class Removal(
        val target: RemovalTarget,
        val mark: NativeRemovalMark,
    ) : NativeSigningAction
    data class Lost(
        val device: Id,
        val mark: NativeRemovalMark,
    ) : NativeSigningAction
    data class Access(
        val change: NativeAccessChange,
        val mark: NativeAccessMark,
    ) : NativeSigningAction
    data class DeleteCollection(
        val collection: Id,
        val mark: NativeCollectionDeleteMark,
    ) : NativeSigningAction
    data class Device(
        val device: Id,
        val lost: Boolean,
    ) : NativeSigningAction
    data class Purge(val revisions: Map<String, Long>) : NativeSigningAction
    class Pair : NativeSigningAction
}

/** Password and platform approval are alternatives. Neither is a reusable unlock of the vault. */
sealed class NativeApproval {
    class Password(internal val value: String) : NativeApproval()

    internal class Device(
        token: NativeAccountToken,
        private val action: NativeSigningAction,
        private val unseal: NativeUnseal,
        private val isActive: () -> Boolean,
        private val invalidated: suspend () -> Unit,
    ) : NativeApproval() {
        private val consumed = Mutex()
        private val binding = NativeBinding(checkNotNull(token.approvalId), token)
        private val wrap = token.signingSeed

        private fun matches(token: NativeAccountToken): Boolean {
            val id = token.approvalId ?: return false
            return wrap == token.signingSeed && binding.context == NativeBinding(id, token).context
        }

        suspend fun consume(
            token: NativeAccountToken,
            command: NativeSigningAction,
        ): NativeOpenedSecret? {
            if (!consumed.tryLock() || !isActive() || command != action) return null
            return try {
                if (matches(token)) unseal.open() else null
            } catch (e: InvalidNativeBinding) {
                invalidated()
                throw e
            }
        }
    }

    internal suspend fun open(
        token: NativeAccountToken,
        wrapping: NativeKeyWrapping,
        action: NativeSigningAction,
    ): NativeOpenedSecret? {
        if (token.pendingRewrap != null || Secret.SigningSeed in token.repair) return null
        return when (this) {
            is Password -> wrapping.openSigningSeed(token, value)
            is Device -> consume(token, action)
        }
    }

    final override fun toString() = "NativeApproval([redacted])"
}

internal fun NativeAccountToken.sameSigningKey(other: NativeAccountToken?): Boolean =
    other != null && id == other.id && account == other.account && device == other.device &&
        person == other.person && signingSeed == other.signingSeed && approvalId == other.approvalId &&
        other.pendingRewrap == null && Secret.SigningSeed !in other.repair
