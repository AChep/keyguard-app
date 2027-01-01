package com.artemchep.keyguard.provider.nativeaccount.pairing

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.common.exception.PremiumException
import com.artemchep.keyguard.common.exception.Readable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.io.runCatchingUnlessCancelled
import com.artemchep.keyguard.common.model.DAppLinkThisDevice
import com.artemchep.keyguard.common.model.isActive
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.staging.StagingSpoolFactory
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetAppLinkThisDevice
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.crypto.PrivateTemporaryDirProvider
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.auth.keyguard.pairing.KeyguardPairing
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRefusal
import com.artemchep.keyguard.feature.nativeaccount.pair.Handshakes
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentTimings
import com.artemchep.keyguard.provider.bitwarden.usecase.internal.AddAccountUtils
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.canPairThroughRelay
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardTransportFactory
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.NativeAccountCleanup
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.link.NativeLinkNetwork
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeSnapshotUse
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeAccountChanged
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessions
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerConnector
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerRoom
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_changed_retry
import com.artemchep.keyguard.res.error_account_already_exists
import com.artemchep.keyguard.res.error_native_pair_account_unavailable
import com.artemchep.keyguard.res.error_native_pair_changed
import com.artemchep.keyguard.res.error_native_pair_cleanup_pending
import com.artemchep.keyguard.res.error_native_pair_history_full
import com.artemchep.keyguard.res.error_native_pair_history_incomplete
import com.artemchep.keyguard.res.error_native_pair_not_host
import com.artemchep.keyguard.res.error_native_pair_password_timeout
import com.artemchep.keyguard.res.error_native_pair_person_removed
import com.artemchep.keyguard.res.error_native_pair_recovery_code_invalid
import com.artemchep.keyguard.res.error_native_pair_recovery_code_unmatched
import com.artemchep.keyguard.res.error_native_pair_recovery_private_vault
import com.artemchep.keyguard.res.error_native_pair_refused
import com.artemchep.keyguard.res.error_native_pair_relay_token
import com.artemchep.keyguard.res.error_native_pair_removed
import com.artemchep.keyguard.res.error_native_refused_stopped
import com.artemchep.keyguard.res.error_native_refused_too_old
import com.artemchep.keyguard.res.native_pair_recovery_data_over_limit_text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** How long a shown code lasts: minutes for flow 1, as linked devices' codes. */
private const val CODE_LIFETIME_MS = 180_000L

/**
 * How long an invitation's code says it lasts (at most 5 days): an
 * hour. The invitation itself lives only while the host's device keeps it open; nothing of it
 * is stored.
 */
private const val INVITE_LIFETIME_MS = 3_600_000L

/** The waits of a pairing of native accounts; the tests make them short. */
data class NativePairingTimings(
    /** How long a shown code lasts. */
    val codeLifetimeMs: Long = CODE_LIFETIME_MS,
    /** The expiry an invitation's code names, from when it is shown. */
    val inviteLifetimeMs: Long = INVITE_LIFETIME_MS,
    /** How long the showing device waits, after its last message, for the other one to close the stream. */
    val lingerMs: Long = 10_000L,
    /** The pause between two attempts to reach the other device in the room of the code. */
    val retryMs: Long = 1_000L,
    /**
     * How long a side waits, after the handshake, while nothing arrives and its person does
     * nothing, before the pairing ends: as long as linked devices give a person to approve.
     */
    val idleMs: Long = EnrollmentTimings.APPROVAL_TIMEOUT_MS,
    /** Override [idleMs] only while a prompt of this device is open. */
    val promptIdleMs: Long? = null,
)

/** Why this device asks for the access token of a relay. */
enum class NativeRelayTokenReason {
    /** The relay the devices meet at wants a token, and this device gave none. */
    MISSING,

    /** The relay the devices meet at rejected the token this device gave. */
    REJECTED,

    /**
     * The account this device is being added to is at another relay than the one it learned of the
     * account through, and may need a token before the first sync. A blank answer goes on without one.
     */
    OPTIONAL,
}

/**
 * Asks for the access token of the relay at [relayUrl], which the other device named: a person
 * gives one only where they recognize the address. A null answer cancels the pairing.
 */
typealias NativeRelayTokenPrompt = suspend (relayUrl: String, reason: NativeRelayTokenReason) -> String?

/** A retry follows an incorrect app password on this same pairing attempt. */
typealias NativePairApproval = suspend (action: NativeSigningAction.Pair, retry: Boolean) -> NativeApproval?

/**
 * Starts the pairings of a native account, as the pairing screens drive
 * them: adding the account to another device (flow 1), inviting a person (flow 2), and
 * recovering a person with their recovery kit (flow 3).
 *
 * In flow 1 either device may show the code: [KeyguardPairing.showCode] or
 * [KeyguardPairing.scanCode] picks the side of this one, and the other device takes the other.
 * An invitation and a recovery have one direction, and ignore the other.
 */
interface NativeAccountPairingLauncher {
    /**
     * This device has the account [accountId] and signs: it adds a new device of its person, or,
     * with an [invitee], shows an invitation. To add a device it can also read the new device's
     * code; [relayToken] is asked only then, where the relay of that code refuses this device.
     * Reports the new person ([onJoined]) only after a successful invitation.
     */
    fun signingPairing(
        accountId: String,
        invitee: String?,
        peerLabel: String,
        scope: CoroutineScope,
        approval: NativePairApproval,
        relayToken: NativeRelayTokenPrompt? = null,
        onJoined: (Id) -> Unit = {},
    ): KeyguardPairing

    /**
     * This device reads a code of the [purpose] its person chose: [PairingPurpose.AddDevice], of
     * an account it is added to (flow 1), or [PairingPurpose.Invite], of an invitation, by which
     * it joins an account as a new person (flow 2). A code of any other purpose is refused
     * before the handshake, a recovery's too: [recover] reads that. Its app [password] is asked
     * for once a code is read, before the handshake, and wraps the person's signing seed (and,
     * joining, the kit's code) once the account is checked.
     *
     * To be added to an account it can show a code instead, at the relay of [codeNetwork], once
     * the app [password] was given. The settings of that relay are not the account's: those come
     * from the device that reads the code.
     *
     * @param relayToken asked where the relay of the code refuses this device, and, where this
     * device showed the code, for the account's relay if that is another one
     * ([NativeRelayTokenReason.OPTIONAL]).
     */
    fun read(
        purpose: PairingPurpose,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt? = null,
        codeNetwork: P2pNetwork = P2pNetwork(),
    ): KeyguardPairing

    /**
     * This device, an active device of anyone in the shareable account [accountId], helps a person
     * recover with their kit on a new device: it shows a code, its person types the six digits the
     * new device shows, and once both persons confirmed it hands the new device the account's
     * statements and every recovery box it holds, read then. It ends with the new device's
     * `deviceAdd` stored. It signs nothing, and asks for no password: nothing secret passes.
     *
     * @param peerLabel what the screens call the new device.
     */
    fun showRecovery(
        accountId: String,
        peerLabel: String,
        scope: CoroutineScope,
    ): KeyguardPairing

    /**
     * This device restores a person with the code of their recovery [kit], as it is on paper, next
     * to a device of anyone in the account that shows a code of [PairingPurpose.Recover]. The
     * [kit] is read at once: one that fails its check ends the pairing before anything else. The
     * characters are the caller's, to wipe once this returns. Then the pairing reads a code as
     * [read] does, and asks for the app [password] before the handshake; it wraps the person's
     * signing seed. It ends with the account installed, no kit's code waiting on it; a code that
     * restores nobody installs nothing.
     */
    fun recover(
        kit: CharArray,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt? = null,
    ): KeyguardPairing
}

/**
 * The app's side of flows 1 to 3: it runs the module's
 * two state machines of each flow over a Noise stream in the room of the code, shows what they
 * ask to show, asks for what they ask, and stores what they end with. The rules
 * are the module's. A secret never reaches a log, an exception's message or a step, and each
 * is wiped on every way out.
 */
@Suppress("LongParameterList") // What a pairing is made of.
class NativeAccountPairings(
    db: VaultDatabaseManager,
    crypto: NativeAccountCrypto,
    enrolment: NativeDeviceEnrolment,
    wrapping: NativeKeyWrapping,
    changed: NativeAccountChanged,
    network: NativeLinkNetwork,
    /** Ends as the vault locks: the connection of a pairing closes at once then. */
    unlocked: Job,
    transportFactory: KeyguardTransportFactory,
    cryptoGenerator: CryptoGenerator,
    cipherEncryptor: CipherEncryptor,
    clock: Clock,
    cleanup: NativeAccountCleanup,
    timings: NativePairingTimings = NativePairingTimings(),
    /** Tells a pairing, in the transaction that takes a removal, which devices the account keeps. */
    sessions: NativeSessions,
    /** Checks hosted pairing on both devices and, with [getAccounts], the account limit on the joining device. */
    getPurchased: GetPurchased,
    getAccounts: GetAccounts,
    /** This device's name and relay settings, including its local access token. */
    getAppLinkThisDevice: GetAppLinkThisDevice,
    temporaryDir: PrivateTemporaryDirProvider = PrivateTemporaryDirProvider.Default,
) : NativeAccountPairingLauncher {
    private val parts = NativePairingParts(
        db = db,
        crypto = crypto,
        enrolment = enrolment,
        wrapping = wrapping,
        changed = changed,
        network = network,
        unlocked = unlocked,
        transportFactory = transportFactory,
        cryptoGenerator = cryptoGenerator,
        cipherEncryptor = cipherEncryptor,
        clock = clock,
        cleanup = cleanup,
        timings = timings,
        sessions = sessions,
        getPurchased = getPurchased,
        getAccounts = getAccounts,
        getAppLinkThisDevice = getAppLinkThisDevice,
        staging = DefaultStagingSpoolFactory(directoryProvider = temporaryDir),
    )

    fun show(
        accountId: String,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
    ): KeyguardPairing =
        signingPairing(accountId, null, peerLabel, scope, { _, _ -> password()?.let(NativeApproval::Password) })

    override fun read(
        purpose: PairingPurpose,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt?,
        codeNetwork: P2pNetwork,
    ): KeyguardPairing =
        NativeJoinerPairing(parts, scope, purpose, peerLabel, password, relayToken, codeNetwork = codeNetwork)

    fun invite(
        accountId: String,
        name: String,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
    ): KeyguardPairing =
        signingPairing(accountId, name, peerLabel, scope, { _, _ -> password()?.let(NativeApproval::Password) })

    override fun signingPairing(
        accountId: String,
        invitee: String?,
        peerLabel: String,
        scope: CoroutineScope,
        approval: NativePairApproval,
        relayToken: NativeRelayTokenPrompt?,
        onJoined: (Id) -> Unit,
    ): KeyguardPairing = if (invitee == null) {
        NativeAddDeviceMemberPairing(parts, scope, accountId, peerLabel, approval, relayToken)
    } else {
        NativeInviteShowerPairing(parts, scope, accountId, invitee, peerLabel, onJoined, approval)
    }

    override fun showRecovery(
        accountId: String,
        peerLabel: String,
        scope: CoroutineScope,
    ): KeyguardPairing = NativeRecoverShowerPairing(parts, scope, accountId, peerLabel)

    override fun recover(
        kit: CharArray,
        peerLabel: String,
        password: KeyguardPasswordPrompt,
        scope: CoroutineScope,
        relayToken: NativeRelayTokenPrompt?,
    ): KeyguardPairing {
        val code = RecoveryKit(parts.primitives).codeOf(kit)
        val typed = code?.let(NativeKitRead::Code) ?: NativeKitRead.Mistyped
        return NativeJoinerPairing(parts, scope, PairingPurpose.Recover, peerLabel, password, relayToken, typed)
    }
}

/** What both sides of a pairing use. */
@Suppress("LongParameterList") // What a pairing is made of.
internal class NativePairingParts(
    val db: VaultDatabaseManager,
    val crypto: NativeAccountCrypto,
    val enrolment: NativeDeviceEnrolment,
    val wrapping: NativeKeyWrapping,
    val changed: NativeAccountChanged,
    private val network: NativeLinkNetwork,
    private val unlocked: Job,
    private val transportFactory: KeyguardTransportFactory,
    private val cryptoGenerator: CryptoGenerator,
    private val cipherEncryptor: CipherEncryptor,
    val clock: Clock,
    val cleanup: NativeAccountCleanup,
    val timings: NativePairingTimings,
    val sessions: NativeSessions,
    private val getPurchased: GetPurchased,
    private val getAccounts: GetAccounts,
    private val getAppLinkThisDevice: GetAppLinkThisDevice,
    val staging: StagingSpoolFactory = DefaultStagingSpoolFactory(),
) {
    companion object {
        const val TAG = "NativePairing"

        /** The name a pairing's connection goes by: it belongs to no account. */
        private const val CONNECTION = "pairing"
    }

    val primitives = enrolment.primitives

    val handshakes = Handshakes(primitives)

    /** Takes what the host's person signs in an invitation, as every statement of the host is taken. */
    val hostSigner = NativeHostSigner(crypto, sessions.snapshots)

    fun nowMillis(): Long = clock.now().toEpochMilliseconds()

    suspend fun thisDevice(): DAppLinkThisDevice = runCatchingNonFatal { getAppLinkThisDevice().first() }
        .getOrNull() ?: DAppLinkThisDevice("", P2pNetwork())

    suspend fun <T> locked(block: (Database) -> T): T = db.mutate(TAG) { database -> block(database) }.bind()

    /** The vault's statement snapshots in the caller's [transaction], under the lock. */
    fun snapshotsIn(transaction: TransactionCallbacks): NativeSnapshotUse? = sessions.snapshots?.within(transaction)

    /**
     * A store of the account of [token] in the caller's [transaction], under the lock: the
     * statements it reads first are taken from the vault's snapshots ([snapshotsIn]).
     */
    fun storeOf(
        database: Database,
        token: NativeAccountToken,
        transaction: TransactionCallbacks,
    ): NativeAccountStore = NativeAccountStore(database, token, primitives, shared = snapshotsIn(transaction))

    /** Joining checks the account limit once, even for recovery. Only hosted pairing needs a purchase. */
    suspend fun pairingRefusal(
        purpose: PairingPurpose,
        relayUrl: String?,
        checkAccountLimit: Boolean = false,
    ): EnrollmentStep.Failed? {
        val recovery = purpose == PairingPurpose.Recover
        if (recovery && !checkAccountLimit) return null
        val premium = getPurchased().first()
        return when {
            checkAccountLimit && !premium.isActive &&
                AddAccountUtils.getPremiumAddAccountPredicateIo(getAccounts).bind() ->
                EnrollmentStep.Failed(KeyguardPairingError.FAILED, PremiumException())

            !recovery && !canPairThroughRelay(premium, relayUrl) ->
                failedStep(KeyguardPairingError.RELAY_PREMIUM_REQUIRED)

            else -> null
        }
    }

    /**
     * Opens a connection of the pairing's own, joins the room of the code with the secret
     * [codeSecret], and runs [block] in it: the room is left, and the connection closed, on
     * every way out. The handshake's prologue names the code's [purpose]. Once [block]
     * returned, the connection first writes what the room queued, such as the close of its
     * stream, for a bounded time, in [drain]; a cancel, the lock included, cuts that short.
     */
    @Suppress("LongParameterList") // One argument per value of the room.
    suspend fun <T> inRoom(
        endpoint: RelayEndpoint,
        codeSecret: ByteArray,
        showsCode: Boolean,
        privateKey: ByteArray,
        expectedPeerKey: ByteArray?,
        purpose: PairingPurpose = PairingPurpose.AddDevice,
        profile: Int = com.artemchep.keyguard.feature.nativeaccount.pair.PAIR_SUITE,
        /** Runs the wait for what the room queued; a removal of the account may end it. */
        drain: suspend (wait: suspend () -> Unit) -> Unit = { it() },
        block: suspend CoroutineScope.(NativePeerRoom) -> T,
    ): T {
        val connection = network.open(CONNECTION, unlocked)
        try {
            val connector = NativePeerConnector(
                relayConnector = connection.relayConnector,
                iceServers = connection.iceServers,
                transportFactory = transportFactory,
                cryptoGenerator = cryptoGenerator,
                cipherEncryptor = cipherEncryptor,
            )
            val spec = connector.pairing(
                endpoint = endpoint,
                codeSecret = codeSecret,
                showsCode = showsCode,
                localPrivateKey = privateKey,
                prologue = handshakes.pairPrologue(purpose),
                profile = profile,
                expectedPeerKey = expectedPeerKey,
            )
            val result = connector.join(spec, block)
            // Bounded by the connector; a failed wait loses the tail at worst.
            drain { runCatchingUnlessCancelled { connection.relayConnector.awaitDrained() } }
            return result
        } finally {
            withContext(NonCancellable) { connection.close() }
        }
    }
}

/**
 * Why a pairing of a native account failed, where the pairing errors of linked devices have no
 * word for it. Its message names the [reason] only.
 */
class NativePairingException(val reason: Reason) :
    IllegalStateException("native_pairing_${reason.name.lowercase()}"),
    Readable {
    enum class Reason {
        RELAY_TOKEN,
        HISTORY_FULL,
        BOXES_FULL,
        HISTORY_INCOMPLETE,
        UPDATE_REQUIRED,
        ACCOUNT_CHANGED,

        /** The other device sent something the module refuses. */
        REFUSED,

        /** What the other device signed no longer fits the account: a new code is needed. */
        CHANGED,

        /** This device has the account already. */
        HELD,

        /** Some files or platform keys from a previous installation remain. */
        CLEANUP_PENDING,

        /** This device was still waiting for its own user to confirm the password. */
        PASSWORD_TIMEOUT,

        /** The new device was removed from the account while the pairing ran. */
        REMOVED,

        /** The person an invitation added, or the host's device that shows it, was removed while it ran. */
        PERSON_REMOVED,

        /** Only an active device of a shareable account's host invites. */
        NOT_HOST,

        /** The account is not on this device, or its format is unsupported. */
        GONE,

        /** A recovery kit's code that fails its check: mistyped. */
        KIT_MISTYPED,

        /** A recovery kit's code that restores nobody in the account of the other device. */
        KIT_RESTORES_NOBODY,

        /** A recovery kit restores nothing in a private account. */
        NOT_SHAREABLE,

        /** This device is no longer an active device of the account. */
        STOPPED,
        ;

        internal val text
            get() = when (this) {
                Reason.RELAY_TOKEN -> Res.string.error_native_pair_relay_token
                Reason.HISTORY_FULL -> Res.string.error_native_pair_history_full
                Reason.BOXES_FULL -> Res.string.native_pair_recovery_data_over_limit_text
                Reason.HISTORY_INCOMPLETE -> Res.string.error_native_pair_history_incomplete
                Reason.UPDATE_REQUIRED -> Res.string.error_native_refused_too_old
                Reason.ACCOUNT_CHANGED -> Res.string.account_changed_retry
                Reason.REFUSED -> Res.string.error_native_pair_refused
                Reason.CHANGED -> Res.string.error_native_pair_changed
                Reason.HELD -> Res.string.error_account_already_exists
                Reason.CLEANUP_PENDING -> Res.string.error_native_pair_cleanup_pending
                Reason.PASSWORD_TIMEOUT -> Res.string.error_native_pair_password_timeout
                Reason.REMOVED -> Res.string.error_native_pair_removed
                Reason.PERSON_REMOVED -> Res.string.error_native_pair_person_removed
                Reason.NOT_HOST -> Res.string.error_native_pair_not_host
                Reason.GONE -> Res.string.error_native_pair_account_unavailable
                Reason.KIT_MISTYPED -> Res.string.error_native_pair_recovery_code_invalid
                Reason.KIT_RESTORES_NOBODY -> Res.string.error_native_pair_recovery_code_unmatched
                Reason.NOT_SHAREABLE -> Res.string.error_native_pair_recovery_private_vault
                Reason.STOPPED -> Res.string.error_native_refused_stopped
            }
    }

    override val title: TextHolder get() = TextHolder.Res(reason.text)
}

/** A failed step: the screens say [reason], or what [NativePairingException.reason] says. */
internal fun failedStep(reason: KeyguardPairingError): EnrollmentStep.Failed = EnrollmentStep.Failed(reason)

internal fun failedStep(reason: NativePairingException.Reason): EnrollmentStep.Failed =
    EnrollmentStep.Failed(KeyguardPairingError.FAILED, NativePairingException(reason))

/** How the module's end of a pairing shows. */
internal fun PairingFailure.toStep(): EnrollmentStep.Failed = when (this) {
    // This device's person said no: the screens say whether the digits differed.
    PairingFailure.DigitsRejected -> failedStep(KeyguardPairingError.CANCELLED)

    // The other device is not the one of the code.
    PairingFailure.WrongKey -> failedStep(KeyguardPairingError.MISMATCH)

    PairingFailure.TooLarge -> failedStep(KeyguardPairingError.TOO_LARGE)

    // A code of a private account, or shown by a device that is not the host's.
    PairingFailure.PrivateAccount,
    PairingFailure.NotHost,
    -> failedStep(NativePairingException.Reason.NOT_HOST)

    // What the host's device held no longer let it sign: a new code is needed.
    PairingFailure.StateChanged -> failedStep(NativePairingException.Reason.CHANGED)

    // This build is below the account's minimum version: on a device that
    // shows a code, or on a new device that was sent an account it is too old for, or what it
    // cannot read. This device needs a newer version of the app.
    PairingFailure.BelowMinimum -> failedStep(KeyguardPairingError.UPDATE_REQUIRED)

    else -> failedStep(NativePairingException.Reason.REFUSED)
}

/**
 * How the module's end of flow 3 shows on the new device: as [toStep], but a code that restores
 * nobody, for whatever reason (no box passes, or its person was removed), says
 * that and no more; and a private account says that a kit restores nothing there.
 */
internal fun PairingFailure.toRecoveryStep(): EnrollmentStep.Failed = when (this) {
    PairingFailure.NothingToRecover,
    PairingFailure.PersonNotActive,
    -> failedStep(NativePairingException.Reason.KIT_RESTORES_NOBODY)

    PairingFailure.PrivateAccount -> failedStep(NativePairingException.Reason.NOT_SHAREABLE)

    else -> toStep()
}

/** How a code the module refuses shows. */
internal fun CodeRefusal.toError(): KeyguardPairingError = when (this) {
    CodeRefusal.Malformed,
    CodeRefusal.NoPurpose,
    CodeRefusal.TwoPurposes,
    -> KeyguardPairingError.INVALID_CODE

    CodeRefusal.NewerVersion,
    CodeRefusal.UnknownPurpose,
    CodeRefusal.NeededExtension,
    -> KeyguardPairingError.UPDATE_REQUIRED

    CodeRefusal.OlderVersion -> KeyguardPairingError.PEER_UPDATE_REQUIRED

    CodeRefusal.OtherScope -> KeyguardPairingError.WRONG_KIND
}
