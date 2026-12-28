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
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceReader
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteReader
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverReader
import com.artemchep.keyguard.feature.p2psync.enroll.EnrollmentRole
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.keyguard.enroll.EnrollmentStep
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingError
import com.artemchep.keyguard.provider.keyguard.enroll.KeyguardPairingNotice
import com.artemchep.keyguard.provider.keyguard.relayHostOrNull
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
import com.artemchep.keyguard.provider.nativeaccount.transport.NativePeerException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/** The bytes of a nonce of the digits. */
private const val NONCE_SIZE = 32

/** The bytes of the X25519 half of a `sessionKey`. */
private const val HANDSHAKE_KEY_SIZE = 32

/**
 * The device that reads a code of the [purpose] its person chose: a code to add a device makes
 * this device a device of the code's account; an invitation makes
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
 * The device keys reach the token only at installation. The install wraps the person's
 * seed and the new kit's code before writing them to the database, using
 * the app password. A recovery kit's code never reaches it: it is in memory
 * until the pairing ends, and wiped then, whatever the end.
 */
internal class NativeReaderPairing(
    parts: NativePairingParts,
    scope: CoroutineScope,
    private val purpose: PairingPurpose,
    peerLabel: String,
    private val password: KeyguardPasswordPrompt,
    private val relayToken: NativeRelayTokenPrompt? = null,
    /** What the person typed of their recovery kit, with [PairingPurpose.Recover] only. */
    private val kit: NativeKitRead? = null,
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

    override fun showCode() = Unit

    override fun scanCode() = begin()

    override val drainGuard: NativePairingGuard? get() = guard

    init {
        // The kit's code is wiped once the job is over, whichever way: one that never started too.
        // Nothing else wipes it while the job may still read it.
        whenOver { kit?.wipe() }
    }

    override suspend fun run(): EnrollmentStep {
        // A kit's code that fails its check is refused before anything else.
        if (kit == NativeKitRead.Mistyped) return failedStep(NativePairingException.Reason.KIT_MISTYPED)
        show(EnrollmentStep.Scanning)
        while (true) {
            val event = events.receive()
            if (event is NativePairingEvent.Code) return read(event.text)
        }
    }

    @Suppress("ReturnCount") // Each refusal of a code ends the pairing.
    private suspend fun read(text: String): EnrollmentStep {
        val code = when (val read = NativePairingCode.readText(text)) {
            is CodeRead.Ok -> read.code
            is CodeRead.Refused -> return failedStep(read.reason.toError())
        }
        try {
            // The person chose what this device does: a code of another purpose does not change it.
            if (!isReadable(code)) {
                return failedStep(KeyguardPairingError.WRONG_KIND)
            }
            if (code.isExpired(parts.nowMillis())) return failedStep(KeyguardPairingError.EXPIRED)
            val device = parts.thisDevice()
            var endpoint = code.relayEndpoint(device.network) ?: return failedStep(KeyguardPairingError.INVALID_CODE)
            // A device of an account this device holds shows the code.
            if (parts.locked { database -> holdsDeviceOf(database, code.showerKey) }) {
                return failedStep(NativePairingException.Reason.HELD)
            }
            // The code determines the relay, even if this device saved a different one.
            parts.pairingRefusal(purpose, code.relay, checkAccountLimit = true)?.let { return it }
            // Finish interrupted removals before the other device can enroll us. The code
            // has no account id, so the install transaction still checks this account.
            parts.cleanup.finish().bind()
            show(EnrollmentStep.Connecting)
            // The app password is asked for before the handshake, not when the seed arrives: a
            // prompt cancelled after the other device stored this device's `deviceAdd` would
            // leave a device that was added and never came.
            val given = password() ?: return failedStep(KeyguardPairingError.CANCELLED)
            val label = NativeDeviceLabel(device.label)
            // Retry only a refusal before joining the room, never a failure during enrolment.
            while (!code.isExpired(parts.nowMillis())) {
                try {
                    return join(code, given, endpoint, label)
                } catch (e: NativePairingException) {
                    val token = endpoint.requestTokenAfter(e, relayToken)
                        ?: return failedStep(KeyguardPairingError.CANCELLED)
                    endpoint = KeyguardRelayDefaults.endpoint(code.relay, code.ice, token)
                }
            }
            return failedStep(KeyguardPairingError.EXPIRED)
        } finally {
            code.secret.fill(0)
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
        }
        return withKit && code.purpose == purpose
    }

    /** Keys remain in memory only for this pairing, including any failed connection. */
    private suspend fun join(
        code: NativePairingCode,
        password: String,
        endpoint: RelayEndpoint,
        device: NativeDeviceLabel,
    ): EnrollmentStep = parts.enrolment.newDeviceKeys(device.label, device.platform).use { keys ->
        val person = if (purpose == PairingPurpose.Invite) parts.enrolment.newJoiningPerson() else null
        person.use {
            val nonce = parts.crypto.randomBytes(NONCE_SIZE)
            var privateKey: ByteArray? = null
            try {
                privateKey = handshakeSecret(parts.primitives, keys.sessionSecret)
                inPairingRoom(endpoint, code, privateKey, keys.handshakeKey) { handshake, wire ->
                    val machine = reader(code, handshake, nonce, keys, person)
                    converse(machine, EnrollmentRole.JOINER) { step ->
                        when (val end = step.end) {
                            null -> {
                                // Once the reader confirms, the other device can commit an addition.
                                if (step.send.isNotEmpty()) {
                                    parts.pairingRefusal(purpose, code.relay)?.let { return@converse it }
                                }
                                wire.send(step.send)
                                null
                            }

                            is PairingEnd.Failed -> if (purpose == PairingPurpose.Recover) {
                                end.failure.toRecoveryStep()
                            } else {
                                end.failure.toStep()
                            }

                            is PairingEnd.Install -> {
                                val result = install(end, keys, person, code, password, endpoint.token)
                                afterInstall(end, result, wire, step.send)
                            }

                            else -> failedStep(KeyguardPairingError.FAILED)
                        }
                    }
                }
            } catch (e: NativePeerException) {
                if (e.reason == NativePeerException.Reason.PEER_KEY) {
                    failedStep(KeyguardPairingError.MISMATCH)
                } else {
                    failedStep(KeyguardPairingError.NETWORK)
                }
            } finally {
                stopGuard?.invoke()
                privateKey?.fill(0)
                nonce.fill(0)
            }
        }
    }

    private fun reader(
        code: NativePairingCode,
        handshake: PairingHandshake,
        nonce: ByteArray,
        keys: NativeDeviceKeys,
        person: NativeJoiningPerson?,
    ): PairingMachine = when (purpose) {
        PairingPurpose.AddDevice -> AddDeviceReader(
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
    }

    /**
     * Wrap outside the lock. Only the transaction decides if cleanup finished and the account
     * is still absent. Mark success after commit, before releasing the lock. Invitations and
     * recoveries wait for peer contact even if the final message was written successfully.
     */
    private suspend fun install(
        joined: PairingEnd.Install,
        keys: NativeDeviceKeys,
        person: NativeJoiningPerson?,
        code: NativePairingCode,
        password: String,
        accessToken: String?,
    ): EnrollmentStep {
        val secrets = when (joined) {
            is PairingEnd.Joined -> joined.secrets
            is PairingEnd.Recovered -> joined.secrets
            is PairingEnd.JoinedAsGuest -> null // Owned by the joining person until the room closes.
        }
        try {
            parts.pairingRefusal(purpose, code.relay)?.let { return it }
            show(EnrollmentStep.Transferring)
            val token = withContext(Dispatchers.Default) {
                parts.enrolment.token(joined, keys, person, password)
            }.copy(
                relayUrl = code.relay,
                iceUrl = code.ice,
                relayAccessToken = accessToken,
                relayStorage = code.relayStorage,
                installedBeforePeer = joined !is PairingEnd.Joined,
            )
            return parts.locked { database ->
                database.transactionWithResult {
                    when {
                        holdsAccount(database, joined.account) -> failedStep(NativePairingException.Reason.HELD)

                        !parts.cleanup.isFinished(database, token.account) ->
                            failedStep(NativePairingException.Reason.CLEANUP_PENDING)

                        else -> {
                            parts.enrolment.install(database, token, joined, parts.clock.now())
                            database.completedPairing(token.id)
                        }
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

private suspend fun RelayEndpoint.requestTokenAfter(
    failure: NativePairingException,
    prompt: NativeRelayTokenPrompt?,
): String? {
    if (failure.reason != NativePairingException.Reason.RELAY_TOKEN || prompt == null || !supportsAccessToken) {
        throw failure
    }
    return prompt(webSocketUrl, token != null)
}

private fun NativePairingCode.relayEndpoint(network: P2pNetwork): RelayEndpoint? {
    // Validate what the code supplied before the endpoint strips a default port.
    val url = relay?.trim().orEmpty()
    if (url.isNotEmpty() && relayHostOrNull(url) == null) return null
    return try {
        KeyguardRelayDefaults.endpointOfCode(relay, ice, network.normalized())
    } catch (_: IllegalArgumentException) {
        null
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
