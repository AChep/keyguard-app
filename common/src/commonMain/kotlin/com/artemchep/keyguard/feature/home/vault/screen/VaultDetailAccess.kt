package com.artemchep.keyguard.feature.home.vault.screen

import arrow.core.Either
import com.artemchep.keyguard.common.io.nullable
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.canDelete
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.model.isPasswordHidden
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyInfo
import com.artemchep.keyguard.common.service.crypto.GpgSshKey
import com.artemchep.keyguard.common.service.crypto.findAuthenticationKeysForSsh
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessDialogIntent
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.detail.bindDetail
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherContentSecrecy
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherLiveRows
import com.artemchep.keyguard.feature.home.vault.screen.content.CipherReferences
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.util.hasWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlin.time.Clock

internal data class VaultDetailTarget(
    val cipher: DSecret,
    val references: CipherReferences,
)

internal data class VaultDetailSelection(
    val account: DAccount,
    val cipher: DSecret,
    // Null only while an item with collection IDs is waiting for the first lookup.
    val collections: List<DCollection>?,
    val references: CipherReferences,
    val write: Boolean,
    val conceal: Boolean,
)

/**
 * Resolve membership against the selected item in the same transformation. Combining
 * a separately selected list of collections can temporarily apply the previous item's
 * permissions. Hidden private collections count towards access too.
 */
internal suspend fun RememberStateFlowScope.vaultDetailAccess(
    account: Flow<DAccount?>,
    target: Flow<VaultDetailTarget?>,
    collections: Flow<Either<Throwable, List<DCollection>>>,
    canWrite: Flow<Boolean>,
    concealFields: Flow<Boolean>,
) = bindDetail(
    inputs = combine(
        account,
        target,
        collections.nullable().onStart { emit(null) },
        canWrite,
        concealFields,
    ) { owner, selected, result, write, conceal ->
        val item = selected?.cipher
        if (owner == null || item == null || owner.id.id != item.accountId) return@combine null
        val all = result?.getOrNull().orEmpty()
        val memberships = when {
            item.collectionIds.isEmpty() -> emptyList()

            result == null -> null

            else ->
                all
                    .filter { it.accountId == item.accountId && it.id in item.collectionIds }
                    .sortedWith(StringComparatorIgnoreCase(descending = true) { it.name })
        }
        VaultDetailSelection(owner, item, memberships, selected.references.withPermissions(all), write, conceal)
    },
) { selection ->
    selection?.let { VaultDetailAccess(this, it) }
}

internal class VaultDetailAccess(
    val binding: DetailBinding,
    selection: VaultDetailSelection,
) {
    val account = selection.account
    val cipher = selection.cipher
    val collections = selection.collections.orEmpty()
    val references = selection.references
    val live = CipherLiveRows(binding.liveScope)
    val known = collections.map { it.id }.toSet().containsAll(cipher.collectionIds)
    val permissionsUnavailable = !known && selection.collections != null
    val hidePasswords = !known || cipher.isPasswordHidden(collections)
    val canAdd = selection.write && known
    private val writable = canAdd && collections.none { it.readOnly }
    val canEdit = writable && !hidePasswords && cipher.canEdit()
    val canDelete = writable && cipher.canDelete()

    // Re-prompt applies to the currently open version only. Wear intentionally skips it.
    private val requiresPrompt = cipher.reprompt && !CurrentPlatform.hasWatch()
    private val grant = MutableStateFlow(!requiresPrompt)
    val granted = grant.asStateFlow()
    private val reveal = MutableStateFlow(Visibility.Event(false, Clock.System.now()))
    val verify: ((() -> Unit) -> Unit)? = if (requiresPrompt) ::authorize else null
    val secrecy = CipherContentSecrecy(
        concealFields = selection.conceal || requiresPrompt,
        hasCanNotSeePassword = hidePasswords,
        verify = verify,
        globalConfig = Visibility.Global(reveal),
        transformUserEvent = { show, setter ->
            if (show) {
                authorize { setter(true) }
            } else {
                setRevealed(false)
            }
        },
    )

    /**
     * The authentication keys of the GPG key that SSH can use. The user may copy
     * them only if they can see the key and have where to save the copy.
     */
    fun gpgSshKeys(gpgKeyInfo: GpgPublicKeyInfo?): List<GpgSshKey> {
        val gpgKey = cipher.gpgKey
            ?.takeIf { cipher.type == DSecret.Type.GpgKey && canAdd && !hidePasswords }
            ?: return emptyList()
        return gpgKeyInfo?.findAuthenticationKeysForSsh(gpgKey).orEmpty()
    }

    fun authorize(block: () -> Unit) {
        if (!binding.isCurrent()) return
        if (granted.value) {
            block()
        } else {
            val intent = binding.createElevatedAccessDialogIntent {
                binding.runIfCurrent {
                    grant.value = true
                    block()
                }
            }
            binding.navigate(intent)
        }
    }

    fun toggleReveal() {
        if (reveal.value.value) setRevealed(false) else authorize { setRevealed(true) }
    }

    private fun setRevealed(value: Boolean) {
        reveal.value = Visibility.Event(value, Clock.System.now())
    }
}
