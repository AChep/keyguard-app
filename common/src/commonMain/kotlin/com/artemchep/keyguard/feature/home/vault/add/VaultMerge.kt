package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.canEdit
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.MergeVersion
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.usecase.CipherMerge
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.presentation.editor.VersionedInput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal const val MERGE_SOURCES = "merge.sources"

/** Compare every source, even if the merge would pick a different item's value. */
internal data class MergeOrigin(
    private val content: DSecret,
    private val elementIds: Map<String, List<String>>,
) {
    override fun toString() = "MergeOrigin([redacted])"
}

private fun DSecret.mergeOrigin(original: DSecret) = MergeOrigin(
    content = copy(
        // Acknowledgements, analysis and key rotations do not change the proposed merge.
        revisionDate = original.revisionDate,
        revision = original.revision,
        service = original.service,
        synced = original.synced,
        ignoredAlerts = original.ignoredAlerts,
        keyBase64 = original.keyBase64,
        login = login?.copy(passwordStrength = null, passwordRevisionDate = null),
    ),
    elementIds = elementIds(),
)

internal fun AddRoute.Args.Merge.origins() = ciphers.map { it.mergeOrigin(it) }

internal fun DSecret.isEditableFrom(original: DSecret): Boolean {
    val writable = !deleted && !service.deleted && canEdit()
    val sameKind = type == original.type && organizationId == original.organizationId
    val needsAuthentication = reprompt && !original.reprompt
    return writable && sameKind && !needsAuthentication
}

private fun List<EditSource<DSecret, CipherVersion>>.matches(originals: List<DSecret>): Boolean =
    size >= 2 && size == originals.size && originals.distinctBy { it.id }.size == size && indices.all { index ->
        val original = originals[index]
        val source = this[index]
        val value = source.value
        val sameItem = value.id == original.id && value.accountId == original.accountId
        val sameVersion = source.version.cipherId == value.id && source.version.accountId == value.accountId
        sameItem && sameVersion && value.isEditableFrom(original)
    }

/** Keep the raw originals paired with their revisions for history and the final transactional check. */
internal fun AddRoute.Args.Merge.observe(
    original: DSecret,
    getCiphers: GetCiphers,
    cipherMerge: CipherMerge,
    onLatest: suspend (DSecret, AddRoute.Args.Merge) -> Unit,
): Flow<VersionedInput<VaultInput, VaultVersion>?> = getCiphers.observeForMerge(ciphers).map { batch ->
    if (batch == null || !batch.matches(ciphers)) return@map null
    val items = batch.map { it.value }
    val combined = cipherMerge(items)
    onLatest(combined, copy(ciphers = items))
    val input = combined.editorInput(original).copy(
        origins = items.mapIndexed { index, item -> item.mergeOrigin(ciphers[index]) },
    )
    VersionedInput(input, MergeVersion(batch))
}

/** Collection permissions change independently of the item revision. */
internal class VaultEditAccess(
    private val canWrite: Boolean,
    collections: List<DCollection>,
    private val accounts: Set<String>? = null,
) {
    private val writable = collections.filterNot { it.readOnly }.mapTo(mutableSetOf()) { it.accountId to it.id }

    fun allows(snapshot: VersionedInput<VaultInput, VaultVersion>): Boolean =
        canWrite && when (val version = snapshot.version) {
            is CipherVersion -> snapshot.input.details.stored?.let(::allows) == true
            is MergeVersion -> version.sources.all { allows(it.value) }
        }

    fun allows(item: DSecret) = canWrite && accounts?.contains(item.accountId) != false &&
        item.collectionIds.all { (item.accountId to it) in writable }
}
