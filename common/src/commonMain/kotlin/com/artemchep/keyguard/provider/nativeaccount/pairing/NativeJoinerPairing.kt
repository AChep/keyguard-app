package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.core.store.bitwarden.normalized
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceJoiner
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteReader
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingRelay
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStep
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverReader
import com.artemchep.keyguard.feature.p2psync.enroll.DisplayMode
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingNotice
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.keyguard.transport.RelayEndpoint
import com.artemchep.keyguard.provider.nativeaccount.NativeDeviceLabel
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.link.handshakeSecret
import com.artemchep.keyguard.provider.nativeaccount.link.supportsAccessToken
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountTokens
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceKeys
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeJoiningPerson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/** The bytes of a nonce of the digits. */
private const val NONCE_SIZE = 32

/** The bytes of the X25519 half of a `sessionKey`. */
private const val HANDSHAKE_KEY_SIZE = 32

/**
 * The new device of a pairing for the [purpose] its person chose. It reads a code: one that adds
 * a device makes it a device of the code's account; an invitation makes
 * it the first device of a new person in a shareable account (flow 2, G); a recovery, with the
 * code of the person's recovery [kit] typed in, makes it a device of that person again (flow 3,
 * N). A code of any other purpose is refused before the handshake, as a code of the wrong kind:
 * the code does not decide what happens to the device. A [kit] whose code fails its check ends
 * the pairing before anything else. It refuses what the module refuses of a code (another scope,
 * expired), and an account it holds already. Then it asks for this device's app [password],
 * which it keeps for the pairing only, to wrap the person's signing seed (and, joining, the kit's
 * code). It generates the device keys in memory and runs the handshake expecting the key
 * the code names. On success it stores the account's token, its statements and its own
 * `deviceAdd` in one transaction (joining, also the
 * person's name record and recovery box, before the `deviceAdd` is sent), and runs the first
 * rebuild: the account shows, and its link starts.
 *
 * To be added to an account ([PairingPurpose.AddDevice]) it can show a code instead
 * ([showCode]), of [PairingPurpose.Join], at the relay of [codeNetwork]. Nothing shows before
 * the app password was given; the code's secret and the device keys are new for each pairing.
 * It learns the account only from the device that read the code, so it refuses one it holds
 * already then, before that device is asked to add it ([accept]). The account comes with relay
 * settings of its own, and a relay that is not the code's may need another access token.
 *
 * The device keys reach the token only at installation. The install wraps the person's
 * seed and the new kit's code before writing them to the database, using
 * the app password. A recovery kit's code never reaches it: it is in memory
 * until the pairing ends, and wiped then, whatever the end.
 */
@Suppress("TooManyFunctions") // The code's two sides, the account it learns of, and the install.
internal class NativeJoinerPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    private val purpose: PairingPurpose,
    peerLabel: String,
    private val password: KeyguardPasswordPrompt,
    private val relayToken: NativeRelayTokenPrompt? = null,
    /** What the person typed of their recovery kit, with [PairingPurpose.Recover] only. */
    private val kit: NativeKitRead? = null,
    /** The relay this device shows its code at, with the access token for it. */
    private val codeNetwork: P2pNetwork = P2pNetwork(),
) : NativePairingRun(parts, scope, peerLabel) {
    /**
     * Hears a removal of the account this pairing installed, from the install on: registered
     * in the hold of the lock that installed it.
     */
    @Volatile
    private var guard: NativePairingGuard? = null

    /** Removes [guard] as a listener. */
    @Volatile
    private var stopGuard: (() -> Unit)? = null

    /** Only a device that is added to an account shows a code: an invitation or a recovery has one direction. */
    override fun showCode() {
        if (purpose == PairingPurpose.AddDevice) begin(DisplayMode.DISPLAYER)
    }

    override fun scanCode() = begin(DisplayMode.SCANNER)

    override val drainGuard: NativePairingGuard? get() = guard

    init {
        // The kit's code is wiped once the job is over, whichever way: one that never started too.
        // Nothing else wipes it while the job may still read it.
        whenOver { kit?.wipe() }
    }

    override suspend fun run(): EnrollmentStep = when {
        // A kit's code that fails its check is refused before anything else.
        kit == NativeKitRead.Mistyped -> failedStep(NativePairingException.Reason.KIT_MISTYPED)

        showsCode -> showing()

        else -> withScannedCode(::isReadable, ::reading)
    }

    private suspend fun showing(): EnrollmentStep {
        val network = codeNetwork.normalized()
        val endpoint = namedRelay(network.relayUrl, network.iceUrl, network)
            ?: return failedStep(KeyguardPairingError.NETWORK)
        return withKeys(network.relayUrl) { password, keys, _ ->
            // The account's relay storage is not this device's to say: message 1 does.
            val relay = PairingRelay(network.relayUrl, network.iceUrl, storage = true)
            withNewCode(PairingPurpose.Join, keys.handshakeKey, relay) { code ->
                atRelay(endpoint, code, relayToken) { join(code, it, password, keys, person = null) }
            }
        }
    }

    @Suppress("ReturnCount") // Each refusal of a code ends the pairing.
    private suspend fun reading(code: NativePairingCode): EnrollmentStep {
        // The code determines the relay, even if this device saved a different one.
        val endpoint = namedRelay(code.relay, code.ice, parts.thisDevice().network)
            ?: return failedStep(KeyguardPairingError.INVALID_CODE)
        // A device of an account this device holds shows the code.
        if (parts.locked { database -> holdsDeviceOf(database, code.showerKey) }) {
            return failedStep(NativePairingException.Reason.HELD)
        }
        return withKeys(code.relay) { password, keys, person ->
            atRelay(endpoint, code, relayToken) { join(code, it, password, keys, person) }
        }
    }

    /**
     * Runs [pair] with the app password and new keys of this device, and of the person an
     * invitation makes, once nothing keeps this device from pairing at [relayUrl]. The keys
     * remain in memory only for this pairing, including any failed connection.
     */
    @Suppress("ReturnCount") // Each way this device does not pair.
    private suspend fun withKeys(
        relayUrl: String?,
        pair: suspend (String, NativeDeviceKeys, NativeJoiningPerson?) -> EnrollmentStep,
    ): EnrollmentStep {
        parts.pairingRefusal(purpose, relayUrl, checkAccountLimit = true)?.let { return it }
        // Finish interrupted removals before the other device can enroll us. No account is
        // known yet, so the install transaction still checks this account.
        parts.cleanup.finish().bind()
        if (!showsCode) show(EnrollmentStep.Connecting)
        // The app password is asked for before the handshake, not when the seed arrives: a
        // prompt cancelled after the other device stored this device's `deviceAdd` would
        // leave a device that was added and never came.
        val given = password() ?: return failedStep(KeyguardPairingError.CANCELLED)
        val device = NativeDeviceLabel(parts.thisDevice().label)
        return parts.enrolment.newDeviceKeys(device.label, device.platform).use { keys ->
            val person = if (purpose == PairingPurpose.Invite) parts.enrolment.newJoiningPerson() else null
            person.use { pair(given, keys, it) }
        }
    }

    /**
     * `true` where [code] is of the purpose the person chose, and a recovery's comes with a kit's
     * code typed in, and nothing else does.
     */
    private fun isReadable(code: NativePairingCode): Boolean {
        val withKit = when (code.purpose) {
            PairingPurpose.AddDevice, PairingPurpose.Invite -> kit == null

            PairingPurpose.Recover -> kit is NativeKitRead.Code

            // Another new device shows that code, and a device of the account reads it.
            PairingPurpose.Join -> false
        }
        return withKit && code.purpose == purpose
    }

    /** Meets the other device in the room of [code] at [endpoint], and ends with the account installed. */
    private suspend fun join(
        code: NativePairingCode,
        endpoint: RelayEndpoint,
        password: String,
        keys: NativeDeviceKeys,
        person: NativeJoiningPerson?,
    ): EnrollmentStep {
        val nonce = parts.crypto.randomBytes(NONCE_SIZE)
        var privateKey: ByteArray? = null
        try {
            privateKey = handshakeSecret(parts.primitives, keys.sessionSecret)
            return inPairingRoom(endpoint, code, privateKey, keys.handshakeKey) { handshake, wire ->
                val machine = machine(code, handshake, nonce, keys, person)
                // The devices meet at the account's relay, unless the other one names another.
                var accountToken = endpoint.token

                suspend fun take(step: PairingStep): EnrollmentStep? = when (val end = step.end) {
                    null -> {
                        // Once this device confirms, the other device can commit an addition.
                        val refusal = if (step.send.isEmpty()) null else parts.pairingRefusal(purpose, code.relay)
                        val ask = step.ask
                        when {
                            refusal != null -> refusal

                            ask is PairingAsk.AcceptAccount -> accept(this, ask, endpoint) { token ->
                                accountToken = token
                                take(machine.step(PairingInput.AccountAccepted))
                            }

                            else -> {
                                wire.send(step.send)
                                null
                            }
                        }
                    }

                    is PairingEnd.Failed -> if (purpose == PairingPurpose.Recover) {
                        end.failure.toRecoveryStep()
                    } else {
                        end.failure.toStep()
                    }

                    is PairingEnd.Install -> {
                        val result = install(end, keys, person, code, password, accountToken)
                        afterInstall(end, result, wire, step.send)
                    }

                    else -> failedStep(KeyguardPairingError.FAILED)
                }
                converse(machine, EnrollmentRole.JOINER, ::take)
            }
        } finally {
            stopGuard?.invoke()
            privateKey?.fill(0)
            nonce.fill(0)
        }
    }

    /**
     * Decides whether this device, which showed the code, takes the account of [ask], which it
     * learns only here: the other device has signed nothing yet, so a refusal leaves no device
     * behind. [accepted] goes on with the access token for the account's relay. The one this
     * device [met] the other at goes only to that relay, and one saved for another relay goes
     * nowhere; where there is none, the person may give one, or leave it blank.
     */
    @Suppress("ReturnCount") // Each reason to refuse the account.
    private suspend fun accept(
        scope: CoroutineScope,
        ask: PairingAsk.AcceptAccount,
        met: RelayEndpoint,
        accepted: suspend (accessToken: String?) -> EnrollmentStep?,
    ): EnrollmentStep? {
        parts.locked { database -> refusal(database, ask.account) }?.let { return it }
        val relay = ask.relay
        val endpoint = namedRelay(relay.url, relay.ice, parts.thisDevice().network)
            ?: return failedStep(NativePairingException.Reason.REFUSED)
        parts.pairingRefusal(purpose, relay.url)?.let { return it }
        if (endpoint.webSocketUrl == met.webSocketUrl) return accepted(met.token)
        if (endpoint.token != null || relayToken == null || !endpoint.supportsAccessToken) {
            return accepted(endpoint.token)
        }
        openPrompt(scope, { relayToken(endpoint.webSocketUrl, NativeRelayTokenReason.OPTIONAL) }) { token ->
            if (token == null) {
                failedStep(KeyguardPairingError.CANCELLED)
            } else {
                accepted(KeyguardRelayDefaults.endpoint(relay.url, relay.ice, token).token)
            }
        }
        return null
    }

    private fun machine(
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
        keys: NativeDeviceKeys,
        person: NativeJoiningPerson?,
    ): PairingMachine = when (purpose) {
        PairingPurpose.AddDevice -> AddDeviceJoiner(
            parts.primitives,
            code,
            handshake,
            nonce,
            keys.joining,
            statementStorage = stages.create(),
        )

        PairingPurpose.Invite -> InviteReader(
            parts.primitives,
            code,
            handshake,
            nonce,
            keys.joining,
            requireNotNull(person).joining,
            statementStorage = stages.create(),
        )

        PairingPurpose.Recover -> RecoverReader(
            parts.primitives,
            code,
            handshake,
            nonce,
            keys.joining,
            (kit as NativeKitRead.Code).code,
            ::nativeSigningKey,
            statementStorage = stages.create(),
            boxStorage = stages.create(),
        )

        PairingPurpose.Join -> error("The purpose of a code, not of a device.")
    }

    /**
     * Wrap outside the lock. Only the transaction decides if cleanup finished and the account
     * is still absent. The relay settings are the code's, or those the other device sent with the
     * account; [accessToken] was given for that relay. Mark success after commit, before releasing
     * the lock. Invitations and recoveries wait for peer contact even if the final message was
     * written successfully.
     */
    private suspend fun install(
        joined: PairingEnd.Install,
        keys: NativeDeviceKeys,
        person: NativeJoiningPerson?,
        code: NativePairingCode,
        password: String,
        accessToken: String?,
    ): EnrollmentStep {
        val relay = (joined as? PairingEnd.Joined)?.relay ?: PairingRelay(code.relay, code.ice, code.relayStorage)
        val secrets = when (joined) {
            is PairingEnd.Joined -> joined.secrets
            is PairingEnd.Recovered -> joined.secrets
            is PairingEnd.JoinedAsGuest -> null // Owned by the joining person until the room closes.
        }
        try {
            parts.pairingRefusal(purpose, relay.url)?.let { return it }
            show(EnrollmentStep.Transferring)
            val token = withContext(Dispatchers.Default) {
                parts.enrolment.token(joined, keys, person, password)
            }.copy(
                relayUrl = relay.url,
                iceUrl = relay.ice,
                relayAccessToken = accessToken,
                relayStorage = relay.storage,
                installedBeforePeer = joined !is PairingEnd.Joined,
            )
            return parts.locked { database ->
                database.transactionWithResult {
                    refusal(database, joined.account) ?: run {
                        parts.enrolment.install(database, token, joined, parts.clock.now())
                        database.completedPairing(token.id)
                    }
                }.also { result ->
                    if (result is EnrollmentStep.Done) {
                        markInstalled(if (joined is PairingEnd.Joined) result else result.unheard())
                        val guard = NativePairingGuard(token.id)
                        stopGuard = parts.sessions.addKeptListener(guard)
                        this.guard = guard
                    }
                }
            }
        } finally {
            secrets?.signingSeed?.fill(0)
            secrets?.sealingSecret?.fill(0)
        }
    }

    /** Guests and restored devices send their deviceAdd only after commit. */
    private suspend fun afterInstall(
        end: PairingEnd.Install,
        result: EnrollmentStep,
        wire: NativePairingWire,
        messages: List<MessageBytes>,
    ): EnrollmentStep {
        if (result !is EnrollmentStep.Done || end is PairingEnd.Joined) return result
        wire.send(messages)
        // A peer also closes when its final write fails. Only sync confirms enrolment.
        awaitClose()
        return result.unheard()
    }

    /** Why this vault can not take [account] now, or null where it can. */
    private fun refusal(
        database: Database,
        account: Id,
    ): EnrollmentStep? = when {
        holdsAccount(database, account) -> failedStep(NativePairingException.Reason.HELD)

        !parts.cleanup.isFinished(database, account.toString()) ->
            failedStep(NativePairingException.Reason.CLEANUP_PENDING)

        else -> null
    }

    /** `true` where an account of this vault holds [account]. */
    private fun holdsAccount(
        database: Database,
        account: Id,
    ): Boolean = database.accountQueries.get().executeAsList().any {
        (it.data_ as? NativeAccountToken)?.account == account.toString()
    }

    /**
     * `true` where a supported account in this vault holds a `deviceAdd` whose `sessionKey`
     * has the X25519 half [showerKey]: a device of an account this device has shows the code.
     */
    private fun holdsDeviceOf(
        database: Database,
        showerKey: PublicBytes,
    ): Boolean {
        val codec = Statements(parts.primitives)
        return database.nativeAccountTokens().any { token ->
            NativeAccountStore(database, token, parts.primitives).keptStatementBytes().any { bytes ->
                val fields = (codec.read(bytes) as? Read.Ok)?.value?.fields?.kind as? DeviceAddFields
                val key = fields?.sessionKey?.toByteArray()?.copyOf(HANDSHAKE_KEY_SIZE)
                key != null && PublicBytes(key) == showerKey
            }
        }
    }
}

private fun EnrollmentStep.Done.unheard(): EnrollmentStep.Done = copy(
    notice = when (notice) {
        null, KeyguardPairingNotice.UNHEARD -> KeyguardPairingNotice.UNHEARD
        else -> KeyguardPairingNotice.UNHEARD_HISTORY_FULL
    },
)

/**
 * What reading the code a person typed of their recovery kit gave: the
 * [Code] it spells, 32 bytes the pairing owns and wipes once its job is over, or that it is
 * [Mistyped], failing its check.
 */
internal sealed interface NativeKitRead {
    class Code(val code: ByteArray) : NativeKitRead {
        override fun toString(): String = "Code([redacted])"
    }

    data object Mistyped : NativeKitRead

    /** Wipes the code, where there is one. */
    fun wipe() {
        (this as? Code)?.code?.fill(0)
    }
}
