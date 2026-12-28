package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.exception.NativeAccountNotSupportedException
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.exception.UnsupportedEnvironmentCopyException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.CopyCipherById
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.CipherSourceDataReconciler
import com.artemchep.keyguard.core.store.bitwarden.attachments
import com.artemchep.keyguard.core.store.bitwarden.name
import com.artemchep.keyguard.core.store.bitwarden.withoutElementIds
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.environments.withoutReferences
import com.artemchep.keyguard.provider.bitwarden.mapper.of
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.usecase.util.CipherParts
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyCipherById
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.bitwarden.usecase.util.canEdit
import com.artemchep.keyguard.provider.bitwarden.usecase.util.withRevisionDate
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import kotlinx.serialization.builtins.serializer
import kotlin.time.Clock

/**
 * Copies items into an account, an organization, a collection and a folder.
 *
 * Where neither the item nor its target is of a native account, the copy is made as it always
 * was. Otherwise:
 * - inside one native account, the account's save makes it from the values as the account
 *   holds them, with the name and the folder that copy gives;
 * - out of a native account, it is a new item made from the row, without the ids of its
 *   elements, its links, its references to other items and its earlier passwords;
 * - into a native account, it is a new item of that account's save, as the copy makes it.
 *
 * @author Artem Chepurnyi
 */
class CopyCipherByIdImpl(
    private val modifyCipherById: ModifyCipherById,
    private val addFolder: AddFolder,
    private val resolveFolderHierarchyMode: ResolveFolderHierarchyMode,
    private val cryptoGenerator: CryptoGenerator,
    private val modifyDatabase: ModifyDatabase,
    private val nativeSave: NativeAccountSave,
    private val nativeBlobs: NativeBlobStore,
) : CopyCipherById {
    companion object {
        private const val TAG = "CopyCipherById.bitwarden"
    }

    override fun invoke(
        cipherIdsToRequests: Map<String, CreateRequest.Ownership2>,
    ): IO<Unit> = ioEffect {
        // Which copies a native account takes part in, read before a folder is made for them.
        val nativeSources = modifyCipherById.nativeCipherIds(cipherIdsToRequests.keys)
            .bind()
        val nativeTargets = modifyCipherById
            .nativeAccountIds(cipherIdsToRequests.values.mapNotNullTo(mutableSetOf()) { it.accountId })
            .bind()
        val r = cipherIdsToRequests
            .mapValues { (key, value) ->
                val folderId = when (val folder = value.folder) {
                    is FolderInfo.None -> null
                    is FolderInfo.New -> {
                        val accountId = AccountId(value.accountId!!)
                        val hierarchyMode = resolveFolderHierarchyMode(accountId)
                            .bind()
                        val rq = listOf(
                            AddFolderRequest(
                                accountId = accountId,
                                name = folder.name,
                                hierarchyMode = hierarchyMode,
                            ),
                        )
                        val rs = addFolder(rq)
                            .bind()
                        rs.first()
                    }

                    is FolderInfo.Id -> folder.id
                }
                CreateRequest.Ownership(
                    accountId = value.accountId,
                    folderId = folderId,
                    organizationId = value.organizationId,
                    collectionIds = value.collectionIds,
                )
            }
        val (native, other) = r.entries.partition { (cipherId, request) ->
            cipherId in nativeSources || request.accountId in nativeTargets
        }
        if (other.isNotEmpty()) {
            invoke2(other.associate { it.key to it.value }).bind()
        }
        if (native.isNotEmpty()) {
            val requests = native.associate { it.key to it.value }
            val sealed = NativeSealedFiles(nativeBlobs)
            sealed.discardUnreleased {
                resealNative(requests, sealed)
                copyNative(requests, sealed).bind()
            }
        }
    }

    /**
     * Records the account of each source as it is read now, outside the lock; and seals the
     * files of each item copied inside its own native account again, each into a new blob under
     * a new key, before the copy's save. Into another account the
     * attachments do not go along.
     */
    private suspend fun resealNative(
        cipherIdsToRequests: Map<String, CreateRequest.Ownership>,
        sealed: NativeSealedFiles,
    ) {
        val rows = modifyDatabase
            .read { database ->
                val rows = cipherIdsToRequests.keys
                    .mapNotNull { cipherId -> database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull() }
                rows.forEach { row -> sealed.recordSource(row.cipherId, row.accountId) }
                val native = database.nativeAccountIds(rows.map { it.accountId })
                rows.filter { row ->
                    row.accountId in native &&
                        cipherIdsToRequests[row.cipherId]?.accountId == row.accountId &&
                        row.data_.attachments.isNotEmpty()
                }
            }
            .bind()
        rows.forEach { row -> sealed.reseal(row.cipherId, row.accountId, row.data_, row.dataRevCounter) }
    }

    private fun invoke2(
        cipherIdsToRequests: Map<String, CreateRequest.Ownership>,
    ): IO<Unit> = modifyCipherById(
        cipherIdsToRequests
            .keys,
        // A copy of a native row, or into a native account, is made by `copyNative`.
        parts = CipherParts.None,
    ) { model ->
        val request = cipherIdsToRequests.getValue(model.cipherId)
        val cipherId = cryptoGenerator.uuid()
        copyOf(model, request, cipherId, iconPreview)
    }.map { Unit }

    /**
     * The copies a native account takes part in, under the vault's lock and in one transaction:
     * the rows of the other accounts, then each native account's save.
     */
    @Suppress("LongMethod") // Each kind of copy, in one transaction.
    private fun copyNative(
        cipherIdsToRequests: Map<String, CreateRequest.Ownership>,
        sealed: NativeSealedFiles,
    ): IO<Unit> = modifyDatabase { database ->
        val dao = database.cipherQueries
        val now = Clock.System.now()
        val rows = cipherIdsToRequests.keys
            .associateWith { cipherId -> dao.getByCipherId(cipherId).executeAsOneOrNull() }
        val nativeAccountIds = database.nativeAccountIds(
            rows.values.mapNotNull { it?.accountId } +
                rows.keys.mapNotNull(sealed::sourceAccountOf) +
                cipherIdsToRequests.values.mapNotNull { it.accountId },
        )
        requireSourcesAsRead(rows, sealed, nativeAccountIds)
        val models = rows.values.filterNotNull()
        val saves = NativeCipherSaves(nativeSave)
        val inserts = mutableListOf<Cipher>()
        models.forEach { model ->
            val request = cipherIdsToRequests.getValue(model.cipherId)
            val fromNative = model.accountId in nativeAccountIds
            // As the copy of the other accounts, a row that was not decoded is not copied.
            if (!fromNative && !model.data_.service.canEdit()) return@forEach
            val cipherId = cryptoGenerator.uuid()
            val copy = copyOf(model, request, cipherId) { id ->
                database.entryIconQueries.getPreview(model.accountId, id).executeAsOneOrNull()
            }
            val targetAccountId = copy.accountId
            val toNative = targetAccountId in nativeAccountIds
            when {
                fromNative && targetAccountId == model.accountId -> saves.add(
                    accountId = targetAccountId,
                    change = NativeChange.Copy(
                        cipherId = model.cipherId,
                        newCipherId = cipherId,
                        parts = listOfNotNull(
                            copiedName(copy.data_.name)
                                .takeIf { copy.data_.name != model.data_.name },
                        ),
                        collection = request.nativeCollection(),
                        view = copy.data_,
                        attachments = sealed.of(model.cipherId),
                    ),
                    // The files were sealed again from the row as it was read then: where it
                    // changed since, the save is handed back, and they go.
                    read = sealed.readOf(model.cipherId),
                )

                fromNative -> {
                    val row = copy.data_.leavingNative()
                    if (toNative) {
                        // The parts this build does not know go along as they are; to an
                        // account of another kind they cannot, as with an export.
                        val carried = nativeSave.laterPartsInTransaction(database, model.accountId, model.cipherId)
                        val change = NativeChange.NewItem(row, request.nativeCollection(), carried)
                        saves.add(targetAccountId, change, row = row)
                    } else {
                        inserts += copy.copy(data_ = row.withRevisionDate(now))
                    }
                }

                else -> saves.add(
                    accountId = targetAccountId,
                    change = NativeChange.NewItem(copy.data_, request.nativeCollection()),
                    row = copy.data_,
                )
            }
        }
        if (inserts.isEmpty() && saves.isEmpty()) {
            return@modifyDatabase ModifyDatabase.Result.unit()
        }
        // The new items first, then nothing else: a copy never takes its source away.
        dao.transaction {
            inserts.forEach { cipher ->
                dao.insert(
                    cipherId = cipher.cipherId,
                    accountId = cipher.accountId,
                    folderId = cipher.folderId,
                    data = cipher.data_,
                    updatedAt = now,
                )
            }
            saves.saveIn(database)
        }
        // The copy's save that lists the files sealed again is written.
        sealed.release()
        val changed = inserts.map { it.accountId } + saves.accountIds
        ModifyDatabase.Result.unit(changedAccountIds = changed.mapTo(mutableSetOf(), ::AccountId))
    }

    /**
     * A source of a native account is the row of the account it was read of before the lock: by
     * its cipher id alone, another account's item of the same id may be read. One that is gone,
     * or of another account, fails the copy as a changed item does.
     */
    private fun requireSourcesAsRead(
        rows: Map<String, Cipher?>,
        sealed: NativeSealedFiles,
        nativeAccountIds: Set<String>,
    ) {
        rows.forEach { (cipherId, row) ->
            val read = sealed.sourceAccountOf(cipherId)
            val native = read in nativeAccountIds || row?.accountId in nativeAccountIds
            if (native && (row == null || row.accountId != read)) throw NativeItemChangedException()
        }
    }

    /** The copy of [model] with the id [cipherId] that [request] asks for, as it always was made. */
    @Suppress("LongMethod") // The copy as it always was made, moved out of its lambda as it is.
    private fun copyOf(
        model: Cipher,
        request: CreateRequest.Ownership,
        cipherId: String,
        iconPreview: (String) -> String?,
    ): Cipher {
        val accountId = request.accountId
        val folderId = request.folderId
        val organizationId = request.organizationId
        val collectionIds = request.collectionIds
        requireNotNull(accountId) { "Cipher must have an account!" }
        require(organizationId == null || collectionIds.isNotEmpty()) {
            "When a cipher belongs to an organization, it must have at " +
                    "least one collection!"
        }

        val changesAccount = accountId != model.data_.accountId
        val changesOwnership = changesAccount ||
                request.organizationId != model.data_.organizationId

        // Provider IDs are scoped to an account. Never reinterpret a source
        // reference as an item in the destination account, even in a batch copy.
        val environment = if (
            changesAccount &&
            (model.data_.type == BitwardenCipher.Type.Environment || model.data_.environment != null)
        ) {
            model.data_.environment?.toDomain().withoutReferences()
                ?.let(BitwardenCipher.Environment::of)
                ?: throw UnsupportedEnvironmentCopyException()
        } else {
            model.data_.environment
        }

        val sourceImage = model.data_.iconImage
        val image = if (changesAccount && sourceImage?.reference != null) {
            EntryImage(png = iconPreview(sourceImage.reference.uuid.toString()))
        } else sourceImage

        var new = model
        new = new.copy(
            data_ = new.data_.withoutElementIds().copy(
                cipherId = cipherId,
                accountId = accountId,
                folderId = folderId,
                organizationId = organizationId,
                collectionIds = collectionIds,
                links = if (changesAccount) emptyList() else model.data_.links,
                environment = environment,
                iconImage = image,
                remoteEntity = null,
            ),
        )
        new = new.copy(
            data_ = new.data_.copy(
                sourceData = CipherSourceDataReconciler.onCopy(
                    source = model.data_,
                    target = new.data_,
                ),
            ),
        )
        new = new.copy(
            cipherId = cipherId,
            accountId = accountId,
            folderId = folderId,
        )
        // We are creating a copy, that means that the new cipher
        // has not been on remote yet.
        new = new.copy(
            data_ = new.data_.copy(
                service = new.data_.service.copy(
                    remote = null,
                    deleted = false,
                ),
            ),
        )
        // TODO: Support copying attachments
        if (changesOwnership) {
            new = new.copy(
                data_ = BitwardenCipher.attachments.set(new.data_, emptyList()),
            )
        }
        // TODO: Check if the name collides
        // If we copy to the same account, then add a prefix to
        // the name.
        if (!changesOwnership) {
            new = new.copy(
                data_ = BitwardenCipher.name.modify(new.data_) { oldName ->
                    "Copy of $oldName"
                },
            )
        }
        return new
    }
}

/**
 * The collection a copy into a native account names: the one the request names, or none, and
 * then the account's one. An item of a native account is in one collection.
 */
private fun CreateRequest.Ownership.nativeCollection(): String? {
    if (collectionIds.size > 1) {
        throw NativeAccountNotSupportedException()
    }
    return collectionIds.singleOrNull()
}

/**
 * A row of a native account as it leaves for another account: without the ids of its elements
 * and without its earlier passwords. Its links and its references to other items the copy
 * already leaves behind.
 */
private fun BitwardenCipher.leavingNative(): BitwardenCipher = withoutElementIds()
    .copy(passwordHistory = emptyList())

/** The part `/name` set to [name], as the stored form writes it; a delete where it has none. */
private fun copiedName(name: String?): NativePartChange = name
    ?.let { NativePartChange.Set("/name", NativeStrictJson.encodeToString(String.serializer(), it), whole = true) }
    ?: NativePartChange.Delete("/name")
