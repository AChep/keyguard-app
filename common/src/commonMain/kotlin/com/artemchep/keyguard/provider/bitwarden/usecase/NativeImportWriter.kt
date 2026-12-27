package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.GpgKeyMetadataResolver
import com.artemchep.keyguard.common.service.environment.checkEnvironmentOperation
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSource
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.ImportCommitStage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.blob.listsNativeBlob
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.Clock

internal fun interface NativeImportWriter {
    suspend fun write(
        batch: ImportBatch,
        source: ImportAttachmentSource,
    )
}

/** Imports files directly into the selected native account, without pending uploads. */
internal class NativeImportWriterImpl(
    private val modifyDatabase: ModifyDatabase,
    private val nativeSave: NativeAccountSave,
    private val blobs: NativeBlobStore,
    private val cryptoGenerator: CryptoGenerator,
    private val base64Service: Base64Service,
    private val getPasswordStrength: GetPasswordStrength,
    private val gpgKeyMetadataResolver: GpgKeyMetadataResolver?,
) : NativeImportWriter {
    override suspend fun write(
        batch: ImportBatch,
        source: ImportAttachmentSource,
    ) {
        val context = currentCoroutineContext()
        val files = NativeBlobBatch(blobs)
        files.discardUnreleased {
            // Sealing uses the database itself. Finish every read outside the write lock.
            batch.onStage(ImportCommitStage.Attachments)
            val attachments = sealAttachments(batch, source, files)
            batch.onStage(ImportCommitStage.Prepare)
            val saves = prepareSave(batch, attachments)
            batch.onStage(ImportCommitStage.Save)
            modifyDatabase { database ->
                context.checkEnvironmentOperation()
                commit(database, saves, files, batch.onItemFailure)
                ModifyDatabase.Result.unit(setOf(batch.accountId))
            }.bind()
            context.ensureActive()
        }
    }

    private suspend fun commit(
        database: Database,
        saves: NativeCipherSaves,
        files: NativeBlobBatch,
        onItemFailure: (Int) -> Unit,
    ) {
        check(files.firstUnreleased != null) { "A native file import requires a sealed attachment." }
        var written = false
        val failure = runCatching {
            database.transaction {
                // Register before the native save adds its sync notification.
                afterCommit { files.release() }
                saves.saveIn(database, onItemFailure)
                written = true
            }
        }.exceptionOrNull() ?: return
        if (!written || failure is Error) throw failure

        // A failed notification must not invite the user to import the same items twice.
        // Release proves the commit. A query listener can throw before release, so
        // check in a fresh transaction under the same lock. One new blob listed by
        // a payload proves the whole atomic save committed.
        files.firstUnreleased?.let { blob ->
            val committed = runCatchingNonFatal {
                database.transactionWithResult(noEnclosing = true) {
                    database.listsNativeBlob(blob.accountId, blob.id)
                }
            }.getOrDefault(false)
            if (!committed) throw failure
            files.release()
            // A callback can cancel itself even though the caller is still active.
            // Return the confirmed write to ModifyDatabase in either case.
            withContext(NonCancellable) {
                runCatchingUnlessCancelled { nativeSave.notifyCommitted(blob.accountId) }
            }
        }
    }

    private suspend fun sealAttachments(
        batch: ImportBatch,
        source: ImportAttachmentSource,
        files: NativeBlobBatch,
    ): List<List<BitwardenCipher.Attachment.Remote>> = runCatchingUnlessCancelled {
        val accountId = batch.accountId.id
        val items = batch.plan.items
        val refs = items.flatMapTo(mutableSetOf()) { item -> item.attachments.map { it.ref } }
        val originals = source.extractForImport(refs, batch.plan, batch.onItemFailure) { _, input ->
            files.seal(accountId, input)
        }
        check(originals.keys == refs)
        // A source can be single-pass. Each occurrence needs a distinct blob
        // and key, including two references on the same item.
        val used = mutableSetOf<String>()
        items.mapIndexed { index, item ->
            withItemFailure(index, batch.onItemFailure) {
                item.attachments.map { attachment ->
                    val original = originals.getValue(attachment.ref)
                    val blob = if (used.add(attachment.ref)) {
                        original
                    } else {
                        files.reseal(accountId, original.id, original.fileKey)
                    }
                    blob.toAttachment(cryptoGenerator.uuid(), attachment.name)
                }
            }
        }
    }.getOrElse { throw it.withoutFileDetails() }

    private suspend fun prepareSave(
        batch: ImportBatch,
        attachments: List<List<BitwardenCipher.Attachment.Remote>>,
    ): NativeCipherSaves {
        val accountId = batch.accountId.id
        val saves = NativeCipherSaves(nativeSave)
        val now = Clock.System.now()
        // Resolve the whole tree in memory. A failed save must leave no folders.
        val ids = batch.folders.associate { it.key to cryptoGenerator.uuid() }
        resolvePlannedFolders(batch.folders, batch.hierarchyMode).forEach { folder ->
            val row = folder.toRequest(batch.accountId, batch.hierarchyMode, ids)
                .toFolder(ids.getValue(folder.key), now)
            saves.add(accountId, NativeChange.NewFolder(row))
        }
        batch.createRequests(ids).forEachIndexed { index, request ->
            withItemFailure(index, batch.onItemFailure) {
                val change = nativeNewItem(request.withResolvedFolder()) { item, _ ->
                    buildCipher(
                        cryptoGenerator = cryptoGenerator,
                        base64Service = base64Service,
                        getPasswordStrength = getPasswordStrength,
                        gpgKeyMetadataResolver = gpgKeyMetadataResolver,
                        request = item,
                        now = now,
                        old = null,
                    ).copy(attachments = attachments[index])
                }
                saves.add(accountId, change, row = change.row)
            }
        }
        return saves
    }

    private fun CreateRequest.withResolvedFolder(): CreateRequest {
        val target = checkNotNull(ownership2)
        val folderId = when (val folder = target.folder) {
            FolderInfo.None -> null
            is FolderInfo.Id -> folder.id
            is FolderInfo.New -> error("The import must allocate its folders before building items.")
        }
        return copy(ownership = target.resolve(folderId))
    }
}
