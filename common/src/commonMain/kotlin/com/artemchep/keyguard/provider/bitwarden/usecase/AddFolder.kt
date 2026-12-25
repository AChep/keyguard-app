package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.usecase.AddFolder
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.usecase.util.ModifyDatabase
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.nativeAccountIds
import com.artemchep.keyguard.provider.nativeaccount.save.requireSaved
import kotlin.time.Clock

/**
 * @author Artem Chepurnyi
 */
class AddFolderImpl(
    private val modifyDatabase: ModifyDatabase,
    private val cryptoGenerator: CryptoGenerator,
    private val nativeSave: NativeAccountSave,
) : AddFolder {
    companion object {
        private const val TAG = "AddFolder.bitwarden"
    }

    override fun invoke(
        requests: Collection<AddFolderRequest>,
    ): IO<List<String>> = modifyDatabase { database ->
        val dao = database.folderQueries
        val now = Clock.System.now()

        val models = requests
            .map { request ->
                val folderId = cryptoGenerator.uuid()
                BitwardenFolder(
                    accountId = request.accountId.id,
                    folderId = folderId,
                    revisionDate = now,
                    name = request.name,
                    parentId = request.parentId,
                    hierarchyMode = request.hierarchyMode,
                    service = BitwardenService(
                        version = BitwardenService.VERSION,
                    ),
                )
            }
        if (models.isEmpty()) {
            return@modifyDatabase ModifyDatabase.Result(
                changedAccountIds = emptySet(),
                value = emptyList(),
            )
        }
        // A folder of a native account is made by its account's save, as
        // an item of the person's private part.
        val nativeAccountIds = database.nativeAccountIds(models.map { it.accountId })
        dao.transaction {
            models.forEach { folder ->
                if (folder.accountId in nativeAccountIds) return@forEach
                dao.insert(
                    folderId = folder.folderId,
                    accountId = folder.accountId,
                    data = folder,
                )
            }
            models
                .filter { it.accountId in nativeAccountIds }
                .groupBy { it.accountId }
                .forEach { (accountId, folders) ->
                    val save = NativeSave(folders.map(NativeChange::NewFolder))
                    nativeSave.inTransaction(database, accountId, save).requireSaved()
                }
        }

        val changedAccountIds = models
            .map { AccountId(it.accountId) }
            .toSet()
        ModifyDatabase.Result(
            changedAccountIds = changedAccountIds,
            // Follows the request order,
            // as the interface promises.
            value = models.map { it.folderId },
        )
    }
}
