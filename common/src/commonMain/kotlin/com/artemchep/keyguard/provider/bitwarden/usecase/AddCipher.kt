package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.service.environment.checkEnvironmentOperation
import com.artemchep.keyguard.feature.environments.editableDefinition
import com.artemchep.keyguard.feature.environments.isWritable
import com.artemchep.keyguard.provider.bitwarden.codec.transport.BitwardenEnvironmentFieldCodec
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.sshagent.bookmarks.withSshBookmarkFields
import com.artemchep.keyguard.common.service.cipherlink.canonicalizeCipherLinkIds
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.AddCipher
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.common.util.useAndClear
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.CipherSourceDataReconciler
import com.artemchep.keyguard.core.store.bitwarden.getUrlChecksumBase64
import com.artemchep.keyguard.core.store.bitwarden.withoutElementIds
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.provider.bitwarden.crypto.keyBase64OrGenerate
import com.artemchep.keyguard.provider.bitwarden.crypto.makeCipherAttachmentCryptoKeyMaterial
import com.artemchep.keyguard.provider.bitwarden.mapper.of
import com.artemchep.keyguard.provider.bitwarden.mapper.toBitwardenTypeOrNull
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncDiffer
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadTarget
import com.artemchep.keyguard.provider.bitwarden.upload.deleteBestEffort
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import com.artemchep.keyguard.data.bitwarden.Cipher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * @author Artem Chepurnyi
 */
class AddCipherImpl(
    private val modifyDatabase: ModifyDatabase,
    private val addFolder: AddFolder,
    private val resolveFolderHierarchyMode: ResolveFolderHierarchyMode,
    private val cryptoGenerator: CryptoGenerator,
    private val getPasswordStrength: GetPasswordStrength,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
    private val base64Service: Base64Service,
    private val pendingUploadCoordinator: PendingUploadCoordinator,
    private val nativeSave: NativeAccountSave,
    private val nativeBlobs: NativeBlobStore,
    private val fileService: FileService,
) : AddCipher {
    companion object {
        private const val TAG = "AddCipher.bitwarden"
    }

    override fun invoke(
        cipherIdsToRequests: Map<String?, CreateRequest>,
    ): IO<List<String>> = createBatch(cipherIdsToRequests, null)

    override fun createBatch(
        cipherIdsToRequests: Map<String?, CreateRequest>,
        onItemFailure: ((Int) -> Unit)?,
    ): IO<List<String>> = ioEffect {
        val unsaved = UnsavedPendingUploads(
            pendingUploadCoordinator = pendingUploadCoordinator,
            files = cipherIdsToRequests.values.flatMap { request ->
                request.attachments
                    .filterIsInstance<CreateRequest.Attachment.Staged>()
                    .map { it.file }
            },
        )
        val sealed = NativeSealedFiles(nativeBlobs)
        unsaved.discardOnFailure {
            sealed.discardUnreleased {
                // A native account's files are sealed outside the lock and before the save,
                // and before a folder is made for them.
                val native = modifyDatabase
                    .read { database -> cipherIdsToRequests.nativeAccountsOf(database) }
                    .bind()
                native.forEach { (cipherId, accountId) ->
                    sealed.seal(cipherId, accountId, cipherIdsToRequests.getValue(cipherId), fileService)
                }
                save(cipherIdsToRequests, unsaved, sealed, onItemFailure).bind()
            }
        }
    }

    private fun save(
        cipherIdsToRequests: Map<String?, CreateRequest>,
        unsaved: UnsavedPendingUploads,
        sealed: NativeSealedFiles,
        onItemFailure: ((Int) -> Unit)?,
    ): IO<List<String>> = ioEffect {
        val requestContext = currentCoroutineContext()
        val requests = cipherIdsToRequests
            .mapValues { (key, request) ->
                val value = request.ownership2!!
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
                        request.checkBeforeCommit?.invoke()
                        val rs = addFolder(rq)
                            .bind()
                        rs.first()
                    }

                    is FolderInfo.Id -> folder.id
                }
                request.copy(ownership = value.resolve(folderId))
            }
        requestContext to requests
    }.flatMap { (requestContext, map) ->
        modifyDatabase { database ->
            // Revalidate after waiting for the vault database mutex. Disabling an
            // integration revokes its authority without canceling ordinary writes.
            requestContext.checkEnvironmentOperation()
            map.values.forEach { it.checkBeforeCommit?.invoke() }
            val dao = database.cipherQueries
            val now = Clock.System.now()
            val oldCiphersMap = map
                .keys
                .filterNotNull()
                .mapNotNull { cipherId ->
                    dao
                        .getByCipherId(cipherId)
                        .executeAsOneOrNull()
                }
                .associateBy { it.cipherId }
            // A native account is known by its token, read under the lock: its rows
            // are written by its save, never here.
            val nativeAccountIds = database.nativeAccountIds(
                map.values.mapNotNull { it.ownership?.accountId } +
                        oldCiphersMap.values.map { it.accountId } +
                        map.values.flatMap { request -> request.merge?.sources.orEmpty().map { it.value.accountId } },
            )
            val nativeSaves = NativeCipherSaves(nativeSave)
            // A source of a merge in a native account gives an item of another account none
            // of its earlier passwords.
            val requests = map.mapValues { (_, request) -> request.withoutEarlierPasswordsLeaving(nativeAccountIds) }
            val build: CipherBuilder = { request, old ->
                BitwardenCipher.of(
                    cryptoGenerator = cryptoGenerator,
                    base64Service = base64Service,
                    getPasswordStrength = getPasswordStrength,
                    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                    now = now,
                    request = request,
                    old = old,
                )
            }
            val cipherIds = mutableListOf<String>()

            map.forEach { (cipherId, request) ->
                database.verifyDeletedCopy(cipherId, request)
                request.expectedVersion?.let { expected ->
                    val row = oldCiphersMap[cipherId]
                    database.verifyEdit(expected, row?.data_, row?.dataRevCounter, request.ownership?.accountId)
                }
            }

            val merges = map.values.mapNotNull { it.merge }
            database.verifyMergeSources(merges, map.keys)
            val models = requests.entries.mapIndexedNotNull { index, (cipherId, request) ->
                withItemFailure(index, onItemFailure) {
                    val oldRow = oldCiphersMap[cipherId]
                    val native = request.ownership?.accountId in nativeAccountIds ||
                            oldRow?.accountId in nativeAccountIds
                    if (native) {
                        val files = sealed.of(cipherId)
                        val nativeBuild: CipherBuilder = { built, old -> build(built, old).withSealedFiles(files) }
                        cipherIds += saveNative(nativeSaves, oldRow, request, nativeBuild)
                        return@withItemFailure null
                    }
                    val old = oldRow?.data_
                    val cipher = build(request, old)
                    prepareCipherPendingUploads(
                        request = request,
                        old = old,
                        cipher = cipher,
                        base64Service = base64Service,
                        pendingUploadCoordinator = pendingUploadCoordinator,
                    ).also { prepared ->
                        unsaved += prepared.createdPendingUploads
                        cipherIds += prepared.cipher.cipherId
                    }
                }
            }
            if (models.isEmpty() && nativeSaves.isEmpty()) {
                return@modifyDatabase ModifyDatabase.Result(
                    changedAccountIds = emptySet(),
                    value = emptyList(),
                )
            }
            val createdPendingUploads = models
                .flatMap { it.createdPendingUploads }
            val removedPendingUploads = models
                .flatMap { it.removedPendingUploads }
            // From here on, persist deletes the files if the write fails.
            unsaved.handOver()
            val originalAccounts = pendingUploadCoordinator.persist(
                createdPendingUploads = createdPendingUploads,
                removedPendingUploads = removedPendingUploads,
            ) {
                // Preparing uploads may suspend after the database lock. Check the
                // original caller again at the last boundary before persistence.
                requestContext.checkEnvironmentOperation()
                map.values.forEach { it.checkBeforeCommit?.invoke() }
                dao.transactionWithResult {
                    map.forEach { (cipherId, request) ->
                        database.verifyDeletedCopy(cipherId, request)
                        request.expectedVersion?.let { expected ->
                            val row = cipherId?.let { dao.getByCipherId(it).executeAsOneOrNull() }
                            database.verifyEdit(expected, row?.data_, row?.dataRevCounter, request.ownership?.accountId)
                        }
                        request.draftLease?.let { database.editorDraftQueries.remove(it) }
                    }
                    val changed = database.applyMergeActions(merges, map.keys, now) { row, action ->
                        if (row.accountId !in nativeAccountIds) return@applyMergeActions false
                        nativeSaves.moveSource(row, action, now)
                        true
                    }
                    models.forEachIndexed { index, prepared ->
                        withItemFailure(index, onItemFailure) {
                            val cipher = prepared.cipher
                            dao.insert(
                                cipherId = cipher.cipherId,
                                accountId = cipher.accountId,
                                folderId = cipher.folderId,
                                data = cipher,
                                updatedAt = cipher.revisionDate,
                            )
                        }
                    }
                    // All of the call, or none: a native save that is not
                    // saved throws, which rolls back the rows of every account.
                    nativeSaves.saveIn(database, onItemFailure)
                    changed
                }
            }
            // The save that lists the sealed files is written: they are the account's now.
            sealed.release()

            val changedAccountIds = models
                .map { AccountId(it.cipher.accountId) }
                .toSet() + originalAccounts + nativeSaves.accountIds.map(::AccountId)
            ModifyDatabase.Result(
                changedAccountIds = changedAccountIds,
                value = cipherIds,
            )
        }
    }

    /**
     * The request [request] of a native account as a change of its save: an edit of [oldRow],
     * or else a new item. A request that edits an item, naming the revision it read, whose row
     * is gone fails: nothing is written.
     *
     * @return the id of the item it writes.
     */
    private suspend fun saveNative(
        nativeSaves: NativeCipherSaves,
        oldRow: Cipher?,
        request: CreateRequest,
        build: CipherBuilder,
    ): String {
        if (oldRow != null) {
            val (change, read) = nativeEdit(
                old = oldRow,
                request = request,
                getPasswordStrength = getPasswordStrength,
                build = build,
            )
            nativeSaves.add(oldRow.accountId, change, read, row = change.after)
            return oldRow.cipherId
        }
        val accountId = requireNotNull(request.ownership?.accountId) { "Cipher must have an account!" }
        val change = nativeNewItem(request, build)
        nativeSaves.add(accountId, change, row = change.row)
        return change.row.cipherId
    }
}

internal fun CreateRequest.Ownership2.resolve(folderId: String?) = CreateRequest.Ownership(
    accountId = accountId,
    folderId = folderId,
    organizationId = organizationId,
    collectionIds = collectionIds,
)

internal data class PreparedCipher(
    val cipher: BitwardenCipher,
    val createdPendingUploads: List<PendingUploadFile>,
    val removedPendingUploads: List<PendingUploadFile>,
)

internal suspend fun prepareCipherPendingUploads(
    request: CreateRequest,
    old: BitwardenCipher?,
    cipher: BitwardenCipher,
    base64Service: Base64Service,
    pendingUploadCoordinator: PendingUploadCoordinator,
): PreparedCipher {
    val localRequestAttachmentsById = request.attachments
        .asSequence()
        .filterIsInstance<CreateRequest.Attachment.Local>()
        .associateBy { it.id }
    val stagedRequestAttachmentIds = request.attachments
        .asSequence()
        .filterIsInstance<CreateRequest.Attachment.Staged>()
        .map { it.id }
        .toSet()
    val oldLocalAttachments = old?.attachments
        .orEmpty()
        .filterIsInstance<BitwardenCipher.Attachment.Local>()
    val oldLocalAttachmentsById = oldLocalAttachments.associateBy { it.id }
    val oldPendingUploadsByRef = oldLocalAttachments.asSequence()
        .mapNotNull { it.pendingUpload }
        .associateBy { it.ref }

    val createdPendingUploads = mutableListOf<PendingUploadFile>()
    val attachments = try {
        cipher.attachments.map { attachment ->
            when (attachment) {
                is BitwardenCipher.Attachment.Remote -> attachment
                is BitwardenCipher.Attachment.Local -> {
                    val pendingUpload = attachment.pendingUpload
                    if (pendingUpload != null) {
                        // Staged by the caller, but new to the vault all the
                        // same: no saved state points at it if the save fails.
                        // Unless the saved cipher does, which keeps it.
                        if (attachment.id in stagedRequestAttachmentIds &&
                            pendingUpload.ref !in oldPendingUploadsByRef
                        ) {
                            createdPendingUploads += pendingUpload
                        }
                        return@map attachment.copy(
                            size = attachment.size ?: pendingUpload.plainSize,
                        )
                    }

                    // An existing attachment the user did not replace still
                    // points at its original source, which may no longer be
                    // readable. Leave it alone instead of re-staging it.
                    val oldAttachment = oldLocalAttachmentsById[attachment.id]
                    val isUnchangedLegacyAttachment = oldAttachment != null &&
                            oldAttachment.pendingUpload == null &&
                            oldAttachment.url == attachment.url
                    if (isUnchangedLegacyAttachment) {
                        return@map attachment
                    }

                    val requestAttachment = requireNotNull(localRequestAttachmentsById[attachment.id]) {
                        "A local cipher attachment must have a source request."
                    }
                    val stagedPendingUpload = requireNotNull(attachment.keyBase64) {
                        "A local cipher attachment must have an encryption key."
                    }
                        .let(base64Service::decode)
                        .useAndClear { borrowedFileKey ->
                            pendingUploadCoordinator.stageAttachment(
                                target = PendingUploadTarget.CipherAttachment(
                                    accountId = cipher.accountId,
                                    cipherId = cipher.cipherId,
                                    attachmentId = attachment.id,
                                ),
                                attachment = requestAttachment,
                                fileKey = borrowedFileKey,
                            )
                        }
                    createdPendingUploads += stagedPendingUpload
                    attachment.copy(
                        size = attachment.size ?: stagedPendingUpload.plainSize,
                        url = if (requestAttachment.openSource != null) {
                            stagedPendingUpload.editorUri()
                        } else {
                            stagedPendingUpload.ref.managedUri ?: attachment.url
                        },
                        pendingUpload = stagedPendingUpload,
                    )
                }
            }
        }
    } catch (e: Throwable) {
        // Also when cancelled: nothing saved points at the files yet.
        withContext(NonCancellable) {
            pendingUploadCoordinator.deleteBestEffort(createdPendingUploads)
        }
        throw e
    }

    val currentPendingUploadRefs = attachments
        .asSequence()
        .filterIsInstance<BitwardenCipher.Attachment.Local>()
        .mapNotNull { it.pendingUpload?.ref }
        .toSet()
    val removedPendingUploads = oldPendingUploadsByRef.values
        .filterNot { it.ref in currentPendingUploadRefs }

    return PreparedCipher(
        cipher = cipher.copy(
            attachments = attachments,
        ),
        createdPendingUploads = createdPendingUploads,
        removedPendingUploads = removedPendingUploads,
    )
}

internal fun CreateRequest.Attachment.Local.toBitwardenLocalAttachment(
    existingAttachment: BitwardenCipher.Attachment.Local?,
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
): BitwardenCipher.Attachment.Local {
    val attachmentKeyBase64 = keyBase64
        ?: existingAttachment?.keyBase64
        ?: cryptoGenerator
            .makeCipherAttachmentCryptoKeyMaterial()
            .let(base64Service::encodeToString)
    return BitwardenCipher.Attachment.Local(
        id = id,
        url = existingAttachment?.pendingUpload?.ref?.managedUri ?: uri.toString(),
        fileName = name,
        size = size,
        keyBase64 = attachmentKeyBase64,
        pendingUpload = existingAttachment?.pendingUpload,
    )
}

/** The row [request] makes of the row [old], as `AddCipher` makes it; null [old] for a new item. */
@Suppress("LongParameterList") // What `AddCipher` builds a row with.
internal suspend fun buildCipher(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    getPasswordStrength: GetPasswordStrength,
    gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
    request: CreateRequest,
    now: Instant,
    old: BitwardenCipher?,
): BitwardenCipher = BitwardenCipher.of(
    cryptoGenerator = cryptoGenerator,
    base64Service = base64Service,
    getPasswordStrength = getPasswordStrength,
    gpgKeyMetadataResolver = gpgKeyMetadataResolver,
    request = request,
    now = now,
    old = old,
)

private suspend fun BitwardenCipher.Companion.of(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    getPasswordStrength: GetPasswordStrength,
    gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
    request: CreateRequest,
    now: Instant,
    old: BitwardenCipher? = null,
): BitwardenCipher {
    val request = request.withSshBookmarkFields()
    val accountId = request.ownership?.accountId
    val folderId = request.ownership?.folderId
    val organizationId = request.ownership?.organizationId
    val collectionIds = request.ownership?.collectionIds.orEmpty()
    require(old?.service?.deleted != true) {
        "Can not modify deleted cipher!"
    }
    requireNotNull(accountId) { "Cipher must have an account!" }
    require(organizationId == null || collectionIds.isNotEmpty()) {
        "When a cipher belongs to an organization, it must have at " +
                "least one collection!"
    }

    // We may want to preserve the metadata of the origin ciphers
    // during the merge process -- for example merging the password
    // history.
    val originCiphers = request.merge?.sources.orEmpty().map { it.value }

    val favourite = request.favorite!!
    val reprompt = when (request.reprompt!!) {
        true -> BitwardenCipher.RepromptType.Password
        false -> BitwardenCipher.RepromptType.None
    }
    val type = request.type?.toBitwardenTypeOrNull()
        ?: error("Cipher must have a type!")

    if (old?.type == BitwardenCipher.Type.Environment) {
        require(old.environment?.toDomain().editableDefinition() != null) {
            "Unsupported environments cannot be edited"
        }
    }
    val environment = if (type == BitwardenCipher.Type.Environment) {
        val payload = requireNotNull(request.environment) { "Environment definition is required" }
        require(payload.isWritable()) {
            "Invalid environment definition"
        }
        BitwardenCipher.Environment(document = payload.document)
    } else null

    var login: BitwardenCipher.Login? = null
    var secureNote: BitwardenCipher.SecureNote? = null
    var card: BitwardenCipher.Card? = null
    var identity: BitwardenCipher.Identity? = null
    var sshKey: BitwardenCipher.SshKey? = null
    var bankAccount: BitwardenCipher.BankAccount? = null
    var driversLicense: BitwardenCipher.DriversLicense? = null
    var passport: BitwardenCipher.Passport? = null
    var gpgKey: BitwardenCipher.GpgKey? = null
    when (type) {
        BitwardenCipher.Type.Login -> {
            login = BitwardenCipher.Login.of(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                getPasswordStrength = getPasswordStrength,
                request = request,
                now = now,
                old = old,
            )
        }

        BitwardenCipher.Type.SecureNote,
        BitwardenCipher.Type.Environment,
        -> {
            secureNote = BitwardenCipher.SecureNote.of(
                request = request,
            )
        }

        BitwardenCipher.Type.Card -> {
            card = BitwardenCipher.Card.of(
                request = request,
            )
        }

        BitwardenCipher.Type.Identity -> {
            identity = BitwardenCipher.Identity.of(
                request = request,
            )
        }

        BitwardenCipher.Type.SshKey -> {
            sshKey = BitwardenCipher.SshKey.of(
                request = request,
            )
        }

        BitwardenCipher.Type.GpgKey -> {
            secureNote = BitwardenCipher.SecureNote.of(
                request = request,
            )
            gpgKey = BitwardenCipher.GpgKey.of(
                request = request,
                old = old?.gpgKey,
                gpgKeyMetadataResolver = gpgKeyMetadataResolver,
            )
        }

        BitwardenCipher.Type.BankAccount -> {
            bankAccount = BitwardenCipher.BankAccount.of(
                request = request,
            )
        }

        BitwardenCipher.Type.DriversLicense -> {
            driversLicense = BitwardenCipher.DriversLicense.of(
                request = request,
            )
        }

        BitwardenCipher.Type.Passport -> {
            passport = BitwardenCipher.Passport.of(
                request = request,
            )
        }
    }

    // The environment editor leaves custom fields untouched. Preserve them even
    // when synced values would fail validation below.
    val keptFields = old
        ?.takeIf { type == BitwardenCipher.Type.Environment && it.type == type }
        ?.fields
    val fields = keptFields ?: request
        .fields
        .map { field ->
            requireNotNull(field.name)

            val fieldType = when (field.type) {
                DSecret.Field.Type.Text -> BitwardenCipher.Field.Type.Text
                DSecret.Field.Type.Hidden -> BitwardenCipher.Field.Type.Hidden
                DSecret.Field.Type.Boolean -> BitwardenCipher.Field.Type.Boolean
                DSecret.Field.Type.Linked -> BitwardenCipher.Field.Type.Linked
            }
            when (fieldType) {
                BitwardenCipher.Field.Type.Text,
                BitwardenCipher.Field.Type.Hidden,
                -> {
                    requireNotNull(field.value)
                    // no additional validation
                }

                BitwardenCipher.Field.Type.Boolean -> {
                    requireNotNull(field.value)
                    // must be a valid boolean
                    field.value.toBooleanStrict()
                }

                BitwardenCipher.Field.Type.Linked -> {
                    requireNotNull(field.linkedId)
                }
            }
            BitwardenCipher.Field(
                type = fieldType,
                name = field.name,
                value = field.value
                    ?.takeIf {
                        fieldType == BitwardenCipher.Field.Type.Text ||
                                fieldType == BitwardenCipher.Field.Type.Hidden ||
                                fieldType == BitwardenCipher.Field.Type.Boolean
                    },
                linkedId = field.linkedId
                    ?.takeIf {
                        fieldType == BitwardenCipher.Field.Type.Linked
                    }
                    ?.let(BitwardenCipher.Field.LinkedId::of),
                elementId = field.elementId,
            )
        }

    val links = canonicalizeCipherLinkIds(
        request.links.map(DSecret.Link::remoteCipherId),
    )
        .map(BitwardenCipher::Link)

    val tags = request.tags
        .filter { it.isNotBlank() }
        .map { tag ->
            BitwardenCipher.Tag(
                name = tag,
            )
        }

    val attachments = kotlin.run {
        val existingAttachmentsMap = old?.attachments
            .orEmpty()
            .associateBy { it.id }
        request
            .attachments
            .mapNotNull { attachment ->
                val existingAttachment = existingAttachmentsMap[attachment.id]
                val newAttachment: BitwardenCipher.Attachment? = when (attachment) {
                    is CreateRequest.Attachment.Remote -> {
                        // Remote attachment can not be created here, it can only
                        // be obtained from the remote server!
                        val out = existingAttachment as? BitwardenCipher.Attachment.Remote
                        out?.copy(fileName = attachment.name)
                    }

                    is CreateRequest.Attachment.Local -> {
                        val existingLocalAttachment = existingAttachment as? BitwardenCipher.Attachment.Local
                        attachment.toBitwardenLocalAttachment(
                            existingAttachment = existingLocalAttachment,
                            cryptoGenerator = cryptoGenerator,
                            base64Service = base64Service,
                        )
                    }

                    is CreateRequest.Attachment.Staged -> attachment.toBitwardenLocalAttachment()
                }
                newAttachment
            }
    }

    val passwordHistory = if (old != null || originCiphers.isNotEmpty()) {
        val list: MutableList<BitwardenCipher.Login.PasswordHistory> = mutableListOf()

        // 1. Add all the password histories from the source
        // ciphers to preserve those.
        originCiphers
            .flatMap { it.passwordHistory }
            .map {
                BitwardenCipher.Login.PasswordHistory(
                    password = it.password,
                    lastUsedDate = it.lastUsedDate,
                )
            }
            .toCollection(list)

        // 2. Add all the password histories from the old cipher.
        old?.passwordHistory
            ?.toCollection(list)

        // 3. Reflect the changes in the old -> current passwords.
        val newPassword = request.login.password
            ?.takeIf { it.isNotEmpty() }
        sequence {
            val oldPassword = old?.login?.password
            if (oldPassword != null) {
                yield(oldPassword)
            }

            val originPasswords = originCiphers
                .asSequence()
                .mapNotNull { it.login?.password }
            yieldAll(originPasswords)
        }
            .distinct()
            .filter { oldPassword ->
                oldPassword != newPassword &&
                        oldPassword.isNotEmpty()
            }
            .map { oldPassword ->
                BitwardenCipher.Login.PasswordHistory(
                    password = oldPassword,
                    lastUsedDate = now,
                )
            }
            .toCollection(list)

        //
        // Track changed fields
        //

        fun BitwardenCipher.Field.shouldBeTracked() =
            this.type == BitwardenCipher.Field.Type.Hidden &&
                    !this.value.isNullOrBlank()

        val oldFieldsNoDuplicates = kotlin.run {
            val originCiphersFields = originCiphers
                .asSequence()
                .flatMap { it.fields }
                .map {
                    val linkedId = it.linkedId?.let(BitwardenCipher.Field.LinkedId::of)
                    val type = when (it.type) {
                        DSecret.Field.Type.Text -> BitwardenCipher.Field.Type.Text
                        DSecret.Field.Type.Hidden -> BitwardenCipher.Field.Type.Hidden
                        DSecret.Field.Type.Boolean -> BitwardenCipher.Field.Type.Boolean
                        DSecret.Field.Type.Linked -> BitwardenCipher.Field.Type.Linked
                    }
                    BitwardenCipher.Field(
                        name = it.name,
                        value = it.value,
                        linkedId = linkedId,
                        type = type,
                    )
                }
            val oldFields = old?.fields
                .orEmpty()
            sequence {
                yieldAll(originCiphersFields)
                yieldAll(oldFields)
            }
                .filter { oldField ->
                    oldField.shouldBeTracked()
                }
                .distinct()
        }
        oldFieldsNoDuplicates.forEach { oldField ->
            val shouldBeTracked = fields
                .none { oldField == it }
            if (shouldBeTracked) {
                val password = oldField.name.orEmpty() + ": " + oldField.value.orEmpty()
                list += BitwardenCipher.Login.PasswordHistory(
                    password = password,
                    lastUsedDate = now,
                )
            }
        }

        //
        // Track changed TOTP token
        //

        val newTotpToken = request.login.totp
            ?.takeIf { it.isNotEmpty() }
        sequence {
            val oldToken = old?.login?.totp
            if (oldToken != null) {
                yield(oldToken)
            }

            val originTokens = originCiphers
                .asSequence()
                .mapNotNull { it.login?.totpRaw }
            yieldAll(originTokens)
        }
            .distinct()
            .filter { oldToken ->
                oldToken != newTotpToken &&
                        oldToken.isNotEmpty()
            }
            .map { oldToken ->
                BitwardenCipher.Login.PasswordHistory(
                    password = "totp: $oldToken",
                    lastUsedDate = now,
                )
            }
            .toCollection(list)

        val shouldDeDuplicateAndSort =
            originCiphers.isNotEmpty()
        if (shouldDeDuplicateAndSort) {
            list
                .distinctBy { it.id }
                .sortedBy { it.lastUsedDate }
        } else {
            list
        }
    } else {
        emptyList()
    }

    val keyBase64 = old.keyBase64OrGenerate(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
    )
    val cipherId = old?.cipherId ?: cryptoGenerator.uuid()
    val createdDate = old?.createdDate ?: request.now
    val deletedDate = request.deletedDate ?: old?.deletedDate
    val archivedDate = request.archivedDate ?: old?.archivedDate
    val customIcon = (request.customIcon ?: old?.customIcon)
        ?.takeUnless { it == KeePassIcon.Key }
    val cipher = BitwardenCipher(
        accountId = accountId,
        cipherId = cipherId,
        folderId = folderId,
        organizationId = organizationId,
        collectionIds = collectionIds,
        revisionDate = SyncDiffer.localEditRevision(now, old?.revisionDate, old?.service?.remote?.revisionDate),
        createdDate = createdDate,
        deletedDate = deletedDate,
        archivedDate = archivedDate,
        expiredDate = old?.expiredDate,
        keyBase64 = keyBase64,
        // service fields
        service = BitwardenService(
            remote = old?.service?.remote,
            deleted = false,
            version = BitwardenService.VERSION,
        ),
        remoteEntity = old?.remoteEntity,
        // common
        name = request.title,
        notes = request.note?.takeIf { it.isNotEmpty() },
        customIcon = customIcon,
        iconImage = when {
            request.iconImage != null -> request.iconImage.forAccount(accountId)
            request.customIcon != null -> EntryImage.None
            else -> old?.iconImage
        },
        favorite = favourite,
        ignoredAlerts = old?.ignoredAlerts.orEmpty(),
        fields = fields,
        links = links,
        tags = tags,
        attachments = attachments,
        reprompt = reprompt,
        // types
        type = type,
        login = login,
        secureNote = secureNote,
        card = card,
        identity = identity,
        sshKey = sshKey,
        bankAccount = bankAccount,
        driversLicense = driversLicense,
        passport = passport,
        gpgKey = gpgKey,
        environment = environment,
        // other
        passwordHistory = passwordHistory,
    )
    val decodedEnvironment = if (cipher.type == BitwardenCipher.Type.SecureNote) {
        BitwardenEnvironmentFieldCodec.decode(cipher.fields)
    } else null
    val finalCipher = if (decodedEnvironment != null) cipher.copy(
        type = BitwardenCipher.Type.Environment,
        environment = decodedEnvironment.environment,
        fields = decodedEnvironment.remainingFields,
    ) else cipher
    val result = finalCipher.copy(
        sourceData = CipherSourceDataReconciler.onEdit(
            old = old,
            new = finalCipher,
        ),
    )
    // A new item (including a merge) owns a new set of elements.
    return if (old == null || request.merge != null) result.withoutElementIds() else result
}

private suspend fun BitwardenCipher.Login.Companion.of(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    getPasswordStrength: GetPasswordStrength,
    request: CreateRequest,
    now: Instant,
    old: BitwardenCipher? = null,
): BitwardenCipher.Login {
    return of(
        cryptoGenerator = cryptoGenerator,
        base64Service = base64Service,
        getPasswordStrength = getPasswordStrength,
        now = now,
        old = old,
        // new fields
        _username = request.login.username,
        _password = request.login.password,
        _totp = request.login.totp,
        _uris = request.uris,
        _fido2Credentials = request.fido2Credentials,
    )
}

internal suspend fun BitwardenCipher.Login.Companion.of(
    cryptoGenerator: CryptoGenerator,
    base64Service: Base64Service,
    getPasswordStrength: GetPasswordStrength,
    now: Instant,
    old: BitwardenCipher? = null,
    // new fields
    _username: String? = old?.login?.username,
    _password: String? = old?.login?.password,
    _totp: String? = old?.login?.totp,
    _uris: List<DSecret.Uri>? = old?.login?.uris
        ?.map { uri ->
            uri.toDomain()
        },
    _fido2Credentials: List<DSecret.Login.Fido2Credentials>? = old?.login?.fido2Credentials
        ?.map { credentials ->
            credentials.toDomain()
        },
): BitwardenCipher.Login {
    val oldLogin = old?.login

    val username = _username?.takeIf { it.isNotEmpty() }
    val password = _password?.takeIf { it.isNotEmpty() }

    val passwordRevisionDate = now
        .takeIf {
            // The password must be v2+ to have the revision date.
            oldLogin != null &&
                    oldLogin.password != password &&
                    (oldLogin.passwordRevisionDate != null || oldLogin.password != null)
        }
        ?: oldLogin?.passwordRevisionDate
        // Password revision date:
        // When we edit or create an item with a password, we must set the
        // passwords revision date. Otherwise you loose the info of when the
        // password was created.
        ?: (old?.revisionDate ?: now)
            .takeIf { password != null }
    val passwordStrength = password
        ?.let { pwd ->
            getPasswordStrength(pwd)
                .map { ps ->
                    BitwardenCipher.Login.PasswordStrength(
                        password = pwd,
                        crackTimeSeconds = ps.crackTimeSeconds,
                        version = ps.version,
                    )
                }
        }?.attempt()?.bind()?.getOrNull()

    val uris = _uris
        .orEmpty()
        .mapNotNull { uri ->
            // Filter out urls that are empty
            if (uri.uri.isEmpty()) {
                return@mapNotNull null
            }

            val match = when (uri.match) {
                null -> null
                DSecret.Uri.MatchType.Domain -> BitwardenCipher.Login.Uri.MatchType.Domain
                DSecret.Uri.MatchType.Host -> BitwardenCipher.Login.Uri.MatchType.Host
                DSecret.Uri.MatchType.StartsWith -> BitwardenCipher.Login.Uri.MatchType.StartsWith
                DSecret.Uri.MatchType.Exact -> BitwardenCipher.Login.Uri.MatchType.Exact
                DSecret.Uri.MatchType.RegularExpression -> BitwardenCipher.Login.Uri.MatchType.RegularExpression
                DSecret.Uri.MatchType.Never -> BitwardenCipher.Login.Uri.MatchType.Never
            }
            val uriChecksumBase64 = BitwardenCipher.Login.Uri.getUrlChecksumBase64(
                cryptoGenerator = cryptoGenerator,
                base64Service = base64Service,
                uri = uri.uri,
            )
            BitwardenCipher.Login.Uri(
                uri = uri.uri,
                uriChecksumBase64 = uriChecksumBase64,
                match = match,
                signatures = uri.signatures.map { signature ->
                    BitwardenCipher.Login.Uri.Signature(
                        certFingerprintSha256 = signature.certFingerprintSha256,
                    )
                },
                elementId = uri.elementId,
            )
        }
    val fido2Credentials = _fido2Credentials
        .orEmpty()
        .map {
            BitwardenCipher.Login.Fido2Credentials(
                credentialId = it.credentialId,
                keyType = it.keyType,
                keyAlgorithm = it.keyAlgorithm,
                keyCurve = it.keyCurve,
                keyValue = it.keyValue,
                rpId = it.rpId,
                rpName = it.rpName,
                counter = it.counter?.toString() ?: "",
                userHandle = it.userHandle,
                userName = it.userName,
                userDisplayName = it.userDisplayName,
                discoverable = it.discoverable.toString(),
                creationDate = it.creationDate,
                prfSecret = it.prfSecret,
                prfSecretWithoutUv = it.prfSecretWithoutUv,
                elementId = it.elementId,
            )
        }

    val totp = _totp?.takeIf { it.isNotEmpty() }
    return BitwardenCipher.Login(
        username = username,
        password = password,
        passwordStrength = passwordStrength,
        passwordRevisionDate = passwordRevisionDate,
        uris = uris,
        fido2Credentials = fido2Credentials,
        totp = totp,
    )
}

private suspend fun BitwardenCipher.SecureNote.Companion.of(
    request: CreateRequest,
): BitwardenCipher.SecureNote = BitwardenCipher.SecureNote(
    type = BitwardenCipher.SecureNote.Type.Generic,
)

private suspend fun BitwardenCipher.SshKey.Companion.of(
    request: CreateRequest,
): BitwardenCipher.SshKey = BitwardenCipher.SshKey(
    privateKey = request.sshKey.privateKey,
    publicKey = request.sshKey.publicKey,
    fingerprint = request.sshKey.fingerprint,
    certificate = request.sshKey.certificate,
    bookmarks = request.sshKey.bookmarks
        .map { bookmark ->
            BitwardenCipher.SshKey.Bookmark(
                name = bookmark.name,
                url = bookmark.url,
            )
        },
)

private suspend fun BitwardenCipher.GpgKey.Companion.of(
    request: CreateRequest,
    old: BitwardenCipher.GpgKey?,
    gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
): BitwardenCipher.GpgKey =
    BitwardenCipher.GpgKey(
        privateKeyArmored = request.gpgKey.privateKeyArmored,
        publicKeyArmored = request.gpgKey.publicKeyArmored,
        fingerprint = request.gpgKey.fingerprint,
        metadata = request.gpgKey.metadata,
    ).resolveGpgMetadata(
        old = old,
        resolver = gpgKeyMetadataResolver,
    )

private suspend fun BitwardenCipher.Card.Companion.of(
    request: CreateRequest,
): BitwardenCipher.Card = BitwardenCipher.Card(
    cardholderName = request.card.cardholderName,
    brand = request.card.brand,
    number = request.card.number,
    expMonth = request.card.expMonth,
    expYear = request.card.expYear,
    code = request.card.code,
)

private suspend fun BitwardenCipher.BankAccount.Companion.of(
    request: CreateRequest,
): BitwardenCipher.BankAccount = BitwardenCipher.BankAccount(
    bankName = request.bankAccount.bankName,
    nameOnAccount = request.bankAccount.nameOnAccount,
    accountType = request.bankAccount.accountType,
    accountNumber = request.bankAccount.accountNumber,
    routingNumber = request.bankAccount.routingNumber,
    branchNumber = request.bankAccount.branchNumber,
    pin = request.bankAccount.pin,
    swiftCode = request.bankAccount.swiftCode,
    iban = request.bankAccount.iban,
    bankContactPhone = request.bankAccount.bankContactPhone,
)

private suspend fun BitwardenCipher.DriversLicense.Companion.of(
    request: CreateRequest,
): BitwardenCipher.DriversLicense = BitwardenCipher.DriversLicense(
    firstName = request.driversLicense.firstName,
    middleName = request.driversLicense.middleName,
    lastName = request.driversLicense.lastName,
    dateOfBirth = request.driversLicense.dateOfBirth,
    licenseNumber = request.driversLicense.licenseNumber,
    issuingCountry = request.driversLicense.issuingCountry,
    issuingState = request.driversLicense.issuingState,
    issueDate = request.driversLicense.issueDate,
    expirationDate = request.driversLicense.expirationDate,
    issuingAuthority = request.driversLicense.issuingAuthority,
    licenseClass = request.driversLicense.licenseClass,
)

private suspend fun BitwardenCipher.Passport.Companion.of(
    request: CreateRequest,
): BitwardenCipher.Passport = BitwardenCipher.Passport(
    surname = request.passport.surname,
    givenName = request.passport.givenName,
    dateOfBirth = request.passport.dateOfBirth,
    sex = request.passport.sex,
    birthPlace = request.passport.birthPlace,
    nationality = request.passport.nationality,
    issuingCountry = request.passport.issuingCountry,
    passportNumber = request.passport.passportNumber,
    passportType = request.passport.passportType,
    nationalIdentificationNumber = request.passport.nationalIdentificationNumber,
    issuingAuthority = request.passport.issuingAuthority,
    issueDate = request.passport.issueDate,
    expirationDate = request.passport.expirationDate,
)

private suspend fun BitwardenCipher.Identity.Companion.of(
    request: CreateRequest,
): BitwardenCipher.Identity = BitwardenCipher.Identity(
    title = request.identity.title,
    firstName = request.identity.firstName,
    middleName = request.identity.middleName,
    lastName = request.identity.lastName,
    address1 = request.identity.address1,
    address2 = request.identity.address2,
    address3 = request.identity.address3,
    city = request.identity.city,
    state = request.identity.state,
    postalCode = request.identity.postalCode,
    country = request.identity.country,
    company = request.identity.company,
    email = request.identity.email,
    phone = request.identity.phone,
    ssn = request.identity.ssn,
    username = request.identity.username,
    passportNumber = request.identity.passportNumber,
    licenseNumber = request.identity.licenseNumber,
)
