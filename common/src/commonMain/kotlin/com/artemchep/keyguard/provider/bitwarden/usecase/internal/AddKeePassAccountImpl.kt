package com.artemchep.keyguard.provider.bitwarden.usecase.internal

import com.artemchep.keyguard.common.exception.AccountAlreadyExistsException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.flatMap
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.io.measure
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveClientFactory
import com.artemchep.keyguard.common.service.keepass.prepareKeePassDatabase
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.webdav.KtorWebDavClientFactory
import com.artemchep.keyguard.common.service.s3.S3ClientFactory
import com.artemchep.keyguard.common.model.toFileLocation
import com.artemchep.keyguard.common.service.s3.toFileLocation
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.service.webdav.WebDavClientFactory
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.common.usecase.QueueSyncById
import com.artemchep.keyguard.common.usecase.SyncById
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.premium
import com.artemchep.keyguard.core.store.bitwarden.FileLocation
import com.artemchep.keyguard.core.store.bitwarden.KeePassToken
import com.artemchep.keyguard.data.Database
import kotlinx.coroutines.Dispatchers

class AddKeePassAccountImpl internal constructor(
    private val getPurchased: GetPurchased,
    private val getAccounts: GetAccounts,
    private val queueSyncById: QueueSyncById,
    private val syncById: SyncById,
    private val windowCoroutineScope: WindowCoroutineScope,
    private val logRepository: LogRepository,
    private val cryptoGenerator: CryptoGenerator,
    private val fileService: FileService,
    private val base64Service: Base64Service,
    private val webDavClientFactory: WebDavClientFactory,
    private val s3ClientFactory: S3ClientFactory,
    private val googleDriveClientFactory: GoogleDriveClientFactory,
    private val stagingSpoolFactory: StagingSpoolFactory,
    private val db: VaultDatabaseManager,
) : AddKeePassAccount {
    companion object {
        private const val TAG = "AddAccount.keepass"
    }

    override fun invoke(
        params: AddKeePassAccountParams,
    ): IO<AccountId> = ioEffect(Dispatchers.Default) {
        val preparedDatabase = prepareKeePassDatabase(
            fileService = fileService,
            params = params,
            webDavClientFactory = webDavClientFactory,
            s3ClientFactory = s3ClientFactory,
            googleDriveClientFactory = googleDriveClientFactory,
            stagingSpoolFactory = stagingSpoolFactory,
        )
        val token = KeePassToken(
            id = cryptoGenerator.uuid(),
            key = KeePassToken.Key(
                passwordBase64 = params.password
                    .encodeToByteArray()
                    .let(base64Service::encodeToString),
                keyBase64 = preparedDatabase.keyData
                    ?.let(base64Service::encodeToString),
            ),
            database = KeePassToken.Database(
                fileName = params.dbFileName,
                location = params.webDav?.let { webDav ->
                    val credentials = webDav.credentials
                    FileLocation.WebDav(
                        url = webDav.url,
                        username = credentials?.username,
                        password = credentials?.password
                            ?.takeIf { it.value.isNotEmpty() },
                        displayName = params.dbFileName,
                    )
                } ?: params.s3?.toFileLocation(
                    displayName = params.dbFileName,
                ) ?: params.googleDrive?.toFileLocation(
                    displayName = params.dbFileName,
                ) ?: FileLocation.Local(
                    uri = params.dbUri,
                    accessToken = params.dbAccessToken,
                    managedByApp = params.managedByApp,
                    displayName = params.dbFileName,
                ),
            ),
        )

        db.mutate(TAG) { database ->
            database.addOrReconnect(
                token = token,
                rootGroupId = preparedDatabase.rootGroupId,
            )
        }.bind()
    }
        // Require premium for adding more than one account.
        // Reconnecting an added database does not add one.
        .premium(
            getPurchased = getPurchased,
            predicate = ioEffect(Dispatchers.Default) {
                val reconnects = params.googleDrive
                    ?.let { db.get().bind().getGoogleDriveAccounts(it.fileId) }
                    .orEmpty()
                    .isNotEmpty()
                !reconnects && AddAccountUtils
                    .getPremiumAddAccountPredicateIo(getAccounts = getAccounts)
                    .bind()
            },
        )
        .flatMap { finalAccountId ->
            when (params.syncMode) {
                AddKeePassAccountParams.SyncMode.Queued -> ioEffect {
                    queueSyncById(finalAccountId)
                        .launchIn(windowCoroutineScope)
                    finalAccountId
                }

                AddKeePassAccountParams.SyncMode.Direct -> syncById(finalAccountId)
                    .map { finalAccountId }
            }
        }
        // Log the time spent adding an account.
        .measure { duration, _ ->
            val message = "Added an account in $duration."
            logRepository.post(TAG, message)
        }
}

/**
 * Adds the [token] as a new account. When an account already uses the
 * same Google Drive file, stores the new location, with its new grant,
 * and the new credentials in that account instead: adding the database
 * again is how the user reconnects an expired grant without losing
 * changes that are not synced yet.
 */
private fun Database.addOrReconnect(
    token: KeePassToken,
    rootGroupId: String,
): AccountId {
    // The root group UUID becomes the profile ID on
    // the first sync. Accounts added before that, or
    // before this check, use the local ID instead.
    val ownerId = profileQueries
        .getByProfileId(profileId = rootGroupId)
        .executeAsOneOrNull()
        ?.accountId
    val reconnected = (token.database.location as? FileLocation.GoogleDrive)
        ?.let { location ->
            getGoogleDriveAccounts(location.fileId)
                // Never take over a database that another account owns.
                .firstOrNull { ownerId == null || it.id == ownerId }
                ?.let { account ->
                    account.copy(
                        // The credentials just opened the file. The
                        // stored ones are stale if the password or key
                        // file changed while the grant was expired.
                        key = token.key,
                        database = account.database.copy(location = location),
                    )
                }
        }
    val result = reconnected
        ?: token.takeIf { ownerId == null }
        ?: throw AccountAlreadyExistsException()
    accountQueries.insert(
        accountId = result.id,
        data = result,
    )
    return AccountId(result.id)
}

/** The KeePass accounts that use the Google Drive file. */
private fun Database.getGoogleDriveAccounts(
    fileId: String,
): List<KeePassToken> = accountQueries
    .get()
    .executeAsList()
    .mapNotNull { it.data_ as? KeePassToken }
    .filter { token ->
        val location = token.database.location as? FileLocation.GoogleDrive
        location?.fileId == fileId
    }
