package com.artemchep.keyguard.common.service.database.vault

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.AfterVersion
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.effectMap
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.map
import com.artemchep.keyguard.common.io.retry
import com.artemchep.keyguard.common.io.shared
import com.artemchep.keyguard.common.model.GpgUsageHistoryRequestType
import com.artemchep.keyguard.common.model.GpgUsageHistoryResponseType
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryClient
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.model.SshUsageHistoryRequestType
import com.artemchep.keyguard.common.model.SshUsageHistoryResponseType
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.database.DatabaseSqlManager
import com.artemchep.keyguard.common.service.database.EnumCodeToLongAdapter
import com.artemchep.keyguard.common.service.database.EnumCodeToStringAdapter
import com.artemchep.keyguard.common.service.database.InstantToLongAdapter
import com.artemchep.keyguard.common.service.database.ObjectToStringAdapter
import com.artemchep.keyguard.common.service.logging.LogRepository
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenEquivalentDomain
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.data.AttachmentOffline
import com.artemchep.keyguard.data.BarcodeUsageHistory
import com.artemchep.keyguard.data.CipherFilter
import com.artemchep.keyguard.data.CipherUsageHistory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.GpgKeyserverState
import com.artemchep.keyguard.data.GpgUsageHistory
import com.artemchep.keyguard.data.GeneratorWordlist
import com.artemchep.keyguard.data.GeneratorEmailRelay
import com.artemchep.keyguard.data.GeneratorHistory
import com.artemchep.keyguard.data.PrivilegedApp
import com.artemchep.keyguard.data.CliAgentUsageHistory
import com.artemchep.keyguard.data.SshUsageHistory
import com.artemchep.keyguard.data.UrlBlock
import com.artemchep.keyguard.data.UrlOverride
import com.artemchep.keyguard.data.WatchtowerThreat
import com.artemchep.keyguard.data.bitwarden.Account
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.data.bitwarden.Collection
import com.artemchep.keyguard.data.bitwarden.EquivalentDomains
import com.artemchep.keyguard.data.bitwarden.Folder
import com.artemchep.keyguard.data.bitwarden.Meta
import com.artemchep.keyguard.data.bitwarden.Organization
import com.artemchep.keyguard.data.bitwarden.Profile
import com.artemchep.keyguard.data.bitwarden.Send
import com.artemchep.keyguard.data.pwnage.AccountBreach
import com.artemchep.keyguard.data.pwnage.PasswordBreach
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Instant
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

class VaultDatabaseManagerImpl(
    private val logRepository: LogRepository,
    private val json: Json,
    private val sqlManager: DatabaseSqlManager<Database>,
    masterKey: MasterKey,
    private val mutationDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : VaultDatabaseManager {
    companion object {
        private const val TAG = "DatabaseManager"

        private val mutex = Mutex()
    }

    private val bitwardenCipherToStringAdapter = BitwardenCipherToStringAdapter(json)
    private val bitwardenSendToStringAdapter = BitwardenSendToStringAdapter(json)
    private val bitwardenCollectionToStringAdapter = BitwardenCollectionToStringAdapter(json)
    private val bitwardenEquivalentDomainsToStringAdapter = BitwardenEquivalentDomainsToStringAdapter(json)
    private val bitwardenFolderToStringAdapter = BitwardenFolderToStringAdapter(json)
    private val bitwardenMetaToStringAdapter = BitwardenMetaToStringAdapter(json)
    private val bitwardenOrganizationToStringAdapter = BitwardenOrganizationToStringAdapter(json)
    private val bitwardenProfileToStringAdapter = BitwardenProfileToStringAdapter(json)
    private val bitwardenTokenToStringAdapter = BitwardenTokenToStringAdapter(json)
    private val hibpAccountBreachToStringAdapter = HibpAccountBreachToStringAdapter(json)

    private val dbIo = io(masterKey)
        .effectMap(Dispatchers.IO) { masterKey ->
            val databaseFactory = { driver: SqlDriver ->
                Database(
                    driver = driver,
                    barcodeUsageHistoryAdapter = BarcodeUsageHistory.Adapter(InstantToLongAdapter),
                    cipherUsageHistoryAdapter = CipherUsageHistory.Adapter(InstantToLongAdapter),
                    sshUsageHistoryAdapter = SshUsageHistory.Adapter(
                        requestAdapter = EnumCodeToLongAdapter(SshUsageHistoryRequestType::of) { it.code },
                        responseAdapter = EnumCodeToLongAdapter(SshUsageHistoryResponseType::of) { it.code },
                        createdAtAdapter = InstantToLongAdapter,
                    ),
                    gpgUsageHistoryAdapter = GpgUsageHistory.Adapter(
                        requestAdapter = EnumCodeToLongAdapter(GpgUsageHistoryRequestType::of) { it.code },
                        responseAdapter = EnumCodeToLongAdapter(GpgUsageHistoryResponseType::of) { it.code },
                        createdAtAdapter = InstantToLongAdapter,
                    ),
                    cliAgentUsageHistoryAdapter = CliAgentUsageHistory.Adapter(
                        clientAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryClient::of) { it.code },
                        requestAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryRequestType::of) { it.code },
                        responseAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryResponseType::of) { it.code },
                        createdAtAdapter = InstantToLongAdapter,
                    ),
                    gpgKeyserverStateAdapter = GpgKeyserverState.Adapter(
                        verificationStatusAdapter = EnumCodeToLongAdapter(
                            decoder = GpgKeyserverVerificationStatus::of,
                            encoder = { it.code },
                        ),
                        publicationStatusAdapter = EnumCodeToLongAdapter(
                            decoder = GpgKeyserverVerificationStatus::of,
                            encoder = { it.code },
                        ),
                        lastCheckedAtAdapter = InstantToLongAdapter,
                        lastRefreshedAtAdapter = InstantToLongAdapter,
                    ),
                    cipherFilterAdapter = CipherFilter.Adapter(
                        updatedAtAdapter = InstantToLongAdapter,
                        createdAtAdapter = InstantToLongAdapter,
                    ),
                    generatorHistoryAdapter = GeneratorHistory.Adapter(InstantToLongAdapter),
                    generatorWordlistAdapter = GeneratorWordlist.Adapter(InstantToLongAdapter),
                    generatorEmailRelayAdapter = GeneratorEmailRelay.Adapter(InstantToLongAdapter),
                    urlBlockAdapter = UrlBlock.Adapter(InstantToLongAdapter),
                    urlOverrideAdapter = UrlOverride.Adapter(InstantToLongAdapter),
                    cipherAdapter = Cipher.Adapter(
                        updatedAtAdapter = InstantToLongAdapter,
                        data_Adapter = bitwardenCipherToStringAdapter,
                    ),
                    sendAdapter = Send.Adapter(bitwardenSendToStringAdapter),
                    collectionAdapter = Collection.Adapter(bitwardenCollectionToStringAdapter),
                    equivalentDomainsAdapter = EquivalentDomains.Adapter(bitwardenEquivalentDomainsToStringAdapter),
                    folderAdapter = Folder.Adapter(bitwardenFolderToStringAdapter),
                    metaAdapter = Meta.Adapter(bitwardenMetaToStringAdapter),
                    organizationAdapter = Organization.Adapter(bitwardenOrganizationToStringAdapter),
                    profileAdapter = Profile.Adapter(bitwardenProfileToStringAdapter),
                    accountAdapter = Account.Adapter(bitwardenTokenToStringAdapter),
                    passwordBreachAdapter = PasswordBreach.Adapter(
                        updatedAtAdapter = InstantToLongAdapter,
                    ),
                    accountBreachAdapter = AccountBreach.Adapter(
                        updatedAtAdapter = InstantToLongAdapter,
                        data_Adapter = hibpAccountBreachToStringAdapter,
                    ),
                    watchtowerThreatAdapter = WatchtowerThreat.Adapter(
                        reportedAtAdapter = InstantToLongAdapter,
                    ),
                    privilegedAppAdapter = PrivilegedApp.Adapter(
                        createdAtAdapter = InstantToLongAdapter,
                    ),
                    attachmentOfflineAdapter = AttachmentOffline.Adapter(
                        keptByAdapter = EnumCodeToStringAdapter(AttachmentOfflineKeptBy::of) { it.code },
                        createdAtAdapter = InstantToLongAdapter,
                        cachedAtAdapter = InstantToLongAdapter,
                    ),
                )
            }
            val callbacks = arrayOf(
                AfterVersion(
                    afterVersion = 11,
                ) { driver ->
                    val ciphers = driver.executeQuery(
                        identifier = null,
                        sql = "SELECT data FROM cipher",
                        mapper = { cursor ->
                            val ciphers = sequence<BitwardenCipher> {
                                while (cursor.next().value) {
                                    val cipher = kotlin.run {
                                        val data = cursor.getString(0)!!
                                        bitwardenCipherToStringAdapter.decode(data)
                                    }
                                    yield(cipher)
                                }
                            }.toList()
                            QueryResult.Value(ciphers)
                        },
                        parameters = 0,
                    ).value
                    ciphers.forEach { cipher ->
                        val sql = "UPDATE cipher SET updatedAt = ? WHERE cipherId = ?"
                        driver.execute(
                            identifier = null,
                            sql = sql,
                            parameters = 2,
                            binders = {
                                val revisionDate = InstantToLongAdapter.encode(cipher.revisionDate)
                                bindLong(0, revisionDate)
                                bindString(1, cipher.cipherId)
                            },
                        )
                    }
                },
            )
            val sqlHelper = sqlManager
                .create(masterKey, databaseFactory, Database.Schema, *callbacks)
                .bind()
            sqlHelper
        }
        .retry { e, attempt ->
            e.printStackTrace()
            false
        }
        .shared("dbIo")

    override fun get() = dbIo.map { it.database }

    override fun <T> mutate(
        tag: String,
        block: suspend (Database) -> T,
    ) = dbIo
        .effectMap(mutationDispatcher) { db ->
            logRepository.add(tag = TAG, message = "Adding '$tag' database lock.")
            mutex.withLock {
                try {
                    block(db.database)
                } finally {
                    withContext(NonCancellable) {
                        logRepository.add(tag = TAG, message = "Removing '$tag' database lock.")
                    }
                }
            }
        }

    /**
     * Changes the password of the database. After executing the function, you must create a
     * new database manager with a new master key.
     */
    override fun changePassword(newMasterKey: MasterKey) = dbIo
        .effectMap(mutationDispatcher) { db ->
            mutex.withLock {
                // A model upgrade may have released the lock to read the old vault.
                db.database.nativeUpgradeGuardQueries.invalidateAll()
                db.changePassword(newMasterKey).bind()
            }
        }
}

private class BitwardenCipherToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenCipher, String> by ObjectToStringAdapter(json)

private class BitwardenSendToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenSend, String> by ObjectToStringAdapter(json)

private class BitwardenCollectionToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenCollection, String> by ObjectToStringAdapter(json)

private class BitwardenEquivalentDomainsToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenEquivalentDomain, String> by ObjectToStringAdapter(json)

private class BitwardenFolderToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenFolder, String> by ObjectToStringAdapter(json)

internal class BitwardenMetaToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenMeta, String> by ObjectToStringAdapter(json)

private class BitwardenOrganizationToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenOrganization, String> by ObjectToStringAdapter(json)

private class BitwardenProfileToStringAdapter(
    private val json: Json,
) : ColumnAdapter<BitwardenProfile, String> by ObjectToStringAdapter(json)

private class BitwardenTokenToStringAdapter(
    private val json: Json,
) : ColumnAdapter<ServiceToken, String> by ObjectToStringAdapter(json)

private class HibpAccountBreachToStringAdapter(
    private val json: Json,
) : ColumnAdapter<HibpBreachGroup, String> by ObjectToStringAdapter(json)
