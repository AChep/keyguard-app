package com.artemchep.keyguard.integration.p2p

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeLimits
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirProvider
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadDirectory
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.keyguard.KeyguardAuthorityKeys
import com.artemchep.keyguard.provider.keyguard.crypto.NativeP2pCrypto
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayQueueBudgets
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountFactory
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.crypto.NativeAccountCryptoImpl
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkNetwork
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinks
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeAccountPairings
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryItem
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistorySource
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.store.NativeOutbox
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceTransfers
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeTransferPeer
import com.artemchep.keyguard.util.io.atomic.AtomicPathComponent
import com.artemchep.keyguard.util.io.atomic.AtomicRelativePath
import com.artemchep.keyguard.util.io.toLocalPath
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration

/** One native account on the same encrypted on-disk database as the other P2P scenarios. */
internal class NativeE2eDevice(
    private val app: P2pE2eDevice,
    transports: KeyguardTransportFactory,
) : AutoCloseable {
    private val db = app.db
    private val crypto = NativeAccountCryptoImpl()
    private val generator = NativeCryptoGenerator()
    private val cipher = NativeCipherEncryptor(generator, Base64ServiceImpl())
    private val hardware = NoNativeHardwareKey()
    private val wrapping = NativeKeyWrapping(hardware)
    private val network = NativeLinkNetwork.unshared(createApplicationJson())

    /** Ends as the device closes, as the vault's lock does: it cuts the connections of the pairings. */
    private val unlocked = Job()
    private val blobs = NativeBlobStore(
        db = db,
        dirProvider = object : PendingUploadDirProvider {
            override suspend fun get(scope: PendingUploadScope) = PendingUploadDirectory(
                root = app.directory.toPath().toLocalPath(),
                relativePath = AtomicRelativePath.fromComponents(
                    AtomicPathComponent.parse(scope.namespace),
                    AtomicPathComponent.parse(scope.accountId),
                ),
            )
        },
        crypto = crypto,
    )
    private val sessions = NativeSessions(db, crypto, Clock.System, blobs = blobs)
    private val save = NativeAccountSave(db, crypto, Clock.System, sessions)
    val links = NativeLinks(
        db = db,
        crypto = crypto,
        sessions = sessions,
        network = network,
        transportFactory = transports,
        cryptoGenerator = generator,
        cipherEncryptor = cipher,
        connectivityService = OnlineConnectivityService,
        clock = Clock.System,
        relayBudgets = RelayQueueBudgets(),
    )

    @Volatile
    var invitationOffset = Duration.ZERO

    val invitationPremium = MutableStateFlow(Premium.PURCHASED)
    val invitations = LinkedVaultInvitations(
        db, NativeP2pCrypto(generator), KeyguardAuthorityKeys(generator, cipher),
        NativeDeviceEnrolment(crypto, wrapping), wrapping, sessions,
        NativeAccountCleanup(db, FileServiceImpl(), hardware, blobs),
        object : GetPurchased {
            override fun invoke() = invitationPremium
        },
        object : GetAccounts {
            override fun invoke() = flowOf(emptyList<DAccount>())
        },
        unlocked,
        object : Clock {
            override fun now() = Clock.System.now() + invitationOffset
        },
    )
    private val pairings = NativeAccountPairings(
        db = db,
        crypto = crypto,
        enrolment = NativeDeviceEnrolment(crypto, wrapping),
        wrapping = wrapping,
        changed = sessions,
        network = network,
        unlocked = unlocked,
        transportFactory = transports,
        cryptoGenerator = generator,
        cipherEncryptor = cipher,
        clock = Clock.System,
        cleanup = NativeAccountCleanup(db, FileServiceImpl(), hardware, blobs),
        sessions = sessions,
        getPurchased = PurchasedPremium,
        getAccounts = object : GetAccounts {
            override fun invoke() = flowOf(emptyList<DAccount>())
        },
        getAppLinkThisDevice = object : GetAppLinkThisDevice {
            override fun invoke() = flowOf(DAppLinkThisDevice(app.name, app.network))
        },
    )

    private lateinit var token: NativeAccountToken
    val id get() = token.id

    suspend fun create(type: AccountType = AccountType.Private) {
        val factory = NativeAccountFactory(crypto, wrapping)
        factory.draft("Owner", type).use { draft ->
            token = factory.token(draft, MASTER_PASSWORD).copy(
                relayUrl = app.network.relayUrl,
                relayStorage = app.network.relayStorage,
            )
            db.mutate(TAG) { database ->
                database.transaction { factory.install(database, token, draft, Clock.System.now()) }
            }.bind()
        }
    }

    suspend fun queuedIntroductionFor(device: String): Boolean = db.mutate(TAG) { database ->
        val queued = NativeOutbox(database, id).rows(Id.parseHex(device))
        Id.parseHex(requireNotNull(token.device)) in queued.statements
    }.bind()

    suspend fun installed(): NativeAccountToken {
        token = db.mutate(TAG) { database ->
            database.accountQueries.get().executeAsList().mapNotNull { it.data_ as? NativeAccountToken }.single()
        }.bind()
        return token
    }

    /**
     * Makes an account and adds [other] to it, or, as a [guest], invites its person. This device
     * shows the code, unless [codeNetwork] is given: then [other] shows its own at that relay.
     */
    suspend fun pair(
        other: NativeE2eDevice,
        guest: Boolean = false,
        codeNetwork: P2pNetwork? = null,
    ) = coroutineScope {
        require(!guest || codeNetwork == null) { "An invitation is shown by the device that has the account." }
        create(if (guest) AccountType.Shareable else AccountType.Private)
        val purpose = if (guest) PairingPurpose.Invite else PairingPurpose.AddDevice
        val member = if (guest) {
            pairings.invite(id, "Guest", other.app.name, { MASTER_PASSWORD }, this)
        } else {
            pairings.show(id, other.app.name, { MASTER_PASSWORD }, this)
        }
        val network = codeNetwork ?: P2pNetwork()
        val joiner = other.pairings.read(purpose, app.name, { MASTER_PASSWORD }, this, codeNetwork = network)
        val (shower, reader) = if (codeNetwork == null) member to joiner else joiner to member
        shower.showCode()
        reader.scanCode()
        reader.await<EnrollmentStep.Scanning>()
        reader.submitCode(shower.await<EnrollmentStep.ShowCode>().code)
        val digits = reader.await<EnrollmentStep.Verify>().sas
        assertTrue(shower.await<EnrollmentStep.Verify>().sas == digits)
        shower.enterDigits(digits)
        reader.approve()
        shower.await<EnrollmentStep.Done>()
        reader.await<EnrollmentStep.Done>()
        other.token = other.db.mutate(TAG) { database ->
            database.accountQueries.get().executeAsList().mapNotNull { it.data_ as? NativeAccountToken }.single()
        }.bind()
        assertEquals(token.relayUrl, other.token.relayUrl)
        assertEquals(token.relayStorage, other.token.relayStorage)
        assertTrue(token.account == other.token.account && token.device != other.token.device)
        assertEquals(guest, token.person != other.token.person)
    }

    private suspend inline fun <reified T : EnrollmentStep> KeyguardPairing.await(): T {
        val next = step.first { it is T || it is EnrollmentStep.Failed }
        return assertIs<T>(next, app.name)
    }

    suspend fun sharedCollection(guest: NativeE2eDevice? = null): String =
        checkNotNull(wrapping.openSigningSeed(token, MASTER_PASSWORD)).use { opened ->
            val signer = NativeHostSigner(crypto)
            db.mutate(TAG) { database ->
                database.transactionWithResult {
                    val now = Clock.System.now()
                    val created = signer.createCollection(database, id, "Shared", opened.secret, now)
                    val collection = assertIs<NativeHostAnswer.Signed>(created).statements.single()
                    if (guest != null) {
                        val person = Id.parseHex(guest.token.person)
                        val grant = signer.grant(database, id, collection, person, GrantLevel.Edit, opened.secret, now)
                        assertIs<NativeHostAnswer.Signed>(grant)
                    }
                    collection.toString()
                }
            }.bind()
        }

    suspend fun add(
        name: String,
        notes: String = "small",
        collection: String? = null,
    ): String {
        val row = BitwardenCipher(
            accountId = id,
            cipherId = ItemIds.text(Id.of(crypto.randomBytes(16))),
            revisionDate = Clock.System.now(),
            service = BitwardenService(),
            name = name,
            notes = notes,
            favorite = false,
            reprompt = BitwardenCipher.RepromptType.None,
            type = BitwardenCipher.Type.SecureNote,
            secureNote = BitwardenCipher.SecureNote(),
        )
        assertIs<NativeSaveAnswer.Saved>(save(id, NativeSave(listOf(NativeChange.NewItem(row, collection)))).bind())
        return row.cipherId
    }

    suspend fun read(cipherId: String): BitwardenCipher? = db.mutate(TAG) { database ->
        database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()?.takeIf { it.accountId == id }?.data_
    }.bind()

    /** A retry can deliver the same entry twice. Its author is the writer, independent of the delivery path. */
    suspend fun assertSingleNoteEditFrom(
        cipherId: String,
        writer: NativeE2eDevice,
    ) {
        val row = assertNotNull(read(cipherId))
        val item = NativeHistoryItem(id, cipherId, row.collectionIds.single(), reprompt = false)
        val history = save.history
        val source = assertIs<NativeHistorySource.Current>(history.observe(item).first())
        assertFalse(source.partial)
        val page = assertNotNull(history.page(item, source))
        assertNull(page.next)
        val event = page.events.single { !it.personal }
        assertEquals(Id.parseHex(writer.token.person), event.author)
        assertEquals(Id.parseHex(checkNotNull(writer.token.device)), event.device)
        assertTrue("/notes" in event.fields.changed)
    }

    fun settledWith(other: NativeE2eDevice): Boolean =
        sessions.isSettled(id, Id.parseHex(checkNotNull(other.token.device)))

    val transfers = Transfers()

    inner class Transfers {
        private val transfers = NativeDeviceTransfers(db, crypto, null, Clock.System, IntakeLimits())

        fun connectionTo(other: NativeE2eDevice) =
            sessions.connection(id, Id.parseHex(checkNotNull(other.token.device)))

        suspend fun sendingTo(other: NativeE2eDevice): List<String> {
            val peer = NativeTransferPeer(
                id,
                Id.parseHex(checkNotNull(token.device)),
                Id.parseHex(checkNotNull(other.token.device)),
            )
            return assertNotNull(transfers.sending(peer, 30).first()).items.map { it.id }
        }
    }

    override fun close() {
        links.close()
        unlocked.cancel()
    }

    private companion object {
        const val TAG = "NativeE2e"
    }
}
