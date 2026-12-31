package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSecrets
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.JoiningDevice
import com.artemchep.keyguard.feature.nativeaccount.pair.JoiningPerson
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHistory
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingRelay
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.StatementBasis
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.installedFormat
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.localToken
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.newSecrets
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeSnapshotUse
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** The bytes of the X25519 half of a `sessionKey`, the key a handshake uses. */
private const val HANDSHAKE_KEY_SIZE = 32
private const val GUEST_SECRET_COUNT = 3

/**
 * The keys a device makes before it pairs to be added to an account: its signing seed and the
 * secret its session keys come from; and what its `deviceAdd` calls it, its [label] and
 * [platform]. The caller keeps them until the pairing ends and [close]s them, which wipes them.
 */
class NativeDeviceKeys internal constructor(
    internal val signingSeed: ByteArray,
    internal val sessionSecret: ByteArray,
    private val sessionKeys: SealingKeys,
    crypto: NativeAccountCrypto,
    primitives: Primitives,
    label: String? = null,
    platform: String? = null,
) : AutoCloseable {
    /**
     * The device as the readers of flows 1 to 3 take it: its Ed25519 key and its ML-DSA-65 key,
     * both of its signing seed, which sign the `deviceSig` of its `deviceAdd` together.
     */
    val joining = JoiningDevice(
        signKey = PublicBytes(crypto.ed25519PublicKey(signingSeed)),
        sessionKeys = sessionKeys,
        pqSignKey = devicePqSignKeyOf(primitives, signingSeed),
        key = nativeDeviceSigningKey(primitives, signingSeed),
        label = label,
        platform = platform,
    )

    /** The X25519 half of its `sessionKey`: the static key of its Noise handshake. */
    val handshakeKey: PublicBytes = PublicBytes(sessionKeys.publicKey.toByteArray().copyOf(HANDSHAKE_KEY_SIZE))

    override fun close() {
        signingSeed.fill(0)
        sessionSecret.fill(0)
        sessionKeys.wipe()
    }

    override fun toString(): String = "NativeDeviceKeys([redacted])"
}

/**
 * The secrets of the person a device that joins an account as a guest makes before it pairs:
 * the signing seed, the sealing secret and the kit's code, each 32 bytes. The caller keeps
 * them until the pairing ends and [close]s them, which wipes them.
 */
class NativeJoiningPerson internal constructor(
    internal val signingSeed: ByteArray,
    internal val sealingSecret: ByteArray,
    internal val kitCode: ByteArray,
) : AutoCloseable {
    /** The person as flow 2's `pair.InviteReader` takes them. */
    val joining = JoiningPerson(signingSeed, sealingSecret, kitCode, nativeSigningKey(signingSeed))

    override fun close() {
        signingSeed.fill(0)
        sealingSecret.fill(0)
        kitCode.fill(0)
    }

    override fun toString(): String = "NativeJoiningPerson([redacted])"
}

/**
 * The inputs of the device that has the account, read under the lock. Adding a device uses the whole history.
 * Invitation and recovery need only genesis and the helper's deviceAdd until approval.
 */
class NativeShowerInputs internal constructor(
    val statements: List<ByteArray>,
    val basis: StatementBasis,
    /** The X25519 half of this device's `sessionKey`: the key of its handshake, and what its code names. */
    val handshakeKey: PublicBytes,
    /** The complete holdings, even if the initial byte list contains only the helper's identity. */
    val held: StatementsHeld,
    /** The account's relay settings: what its code, or message 1 to a device that showed one, names. */
    val relay: PairingRelay,
) {
    override fun toString(): String = "NativeShowerInputs(${statements.size} statements)"
}

/**
 * The app's side of adding an account to a device, for the pairing's screens and transport to
 * call around the module's `pair.AddDeviceMember` and `pair.AddDeviceJoiner`:
 *
 * - On the device that is added: [newDeviceKeys] before it pairs; on `PairingEnd.Joined`, the
 *   [token] outside the lock (Argon2id wraps the person's signing seed), then [install] under
 *   it, which stores the token and the statements and runs the first rebuild.
 * - On the device that has the account: [showerInputs] under the lock; on `PairingEnd.Added`,
 *   [takeAdded] under it, which takes the new device's `deviceAdd` as any statement.
 *
 * Every statement is taken by the module's rules.
 */
@Suppress("TooManyFunctions") // Each side of each flow, and what it stores.
class NativeDeviceEnrolment(
    private val crypto: NativeAccountCrypto,
    private val wrapping: NativeKeyWrapping,
) {
    val primitives = Primitives(crypto)

    private val statementCodec = Statements(primitives)

    /**
     * Draws a device's own keys, made before it pairs, with what its `deviceAdd` calls it, its
     * [label] and [platform], where given. The caller closes them.
     */
    fun newDeviceKeys(
        label: String? = null,
        platform: String? = null,
    ): NativeDeviceKeys = crypto.newSecrets(2) { (signingSeed, sessionSecret) ->
        val keys = SealingKeys.of(primitives, sessionSecret)
        var handed = false
        try {
            NativeDeviceKeys(signingSeed, sessionSecret, keys, crypto, primitives, label, platform)
                .also { handed = true }
        } finally {
            if (!handed) keys.wipe()
        }
    }

    // ---------------------------------------------------------------- the device that has the account

    /**
     * What the device that has the account [accountId] hands flow 1, inside the caller's
     * transaction; with [shared], the vault's snapshots in it, which the statements are taken from.
     */
    @Suppress("ReturnCount") // No account, or no keys of its own.
    fun showerInputs(
        database: Database,
        accountId: String,
        shared: NativeSnapshotUse? = null,
        history: (NativeAccountStore) -> List<ByteArray> = NativeAccountStore::keptStatementBytes,
    ): NativeShowerInputs? {
        val token = database.nativeAccountToken(accountId) ?: return null
        val sessionSecret = (token.deviceKeys as? NativeAccountToken.DeviceKeys.InVault)
            ?.sessionSecret
            ?.let(Base64::decode)
            ?: return null
        val sessionKeys = try {
            SealingKeys.of(primitives, sessionSecret)
        } finally {
            sessionSecret.fill(0)
        }
        val key = PublicBytes(sessionKeys.publicKey.toByteArray().copyOf(HANDSHAKE_KEY_SIZE))
        sessionKeys.wipe()
        val store = NativeAccountStore(database, token, primitives, shared = shared)
        val held = store.statements()
        val relay = PairingRelay(token.relayUrl, token.iceUrl, token.relayStorage)
        return NativeShowerInputs(history(store), statementBasis(held), key, held, relay)
    }

    /**
     * Takes the new device's `deviceAdd` on the device that showed the code in flow 1.
     * After the protocol accepts it, the statement pass checks for affected entries
     * in the same transaction. The caller notifies the account's sessions after commit.
     */
    fun takeAdded(
        database: Database,
        accountId: String,
        added: PairingEnd.Added,
        now: Instant,
        /** The vault's snapshots in the caller's transaction, which the statements are taken from. */
        shared: NativeSnapshotUse? = null,
    ): StatementAnswer {
        val token = database.nativeAccountToken(accountId) ?: return StatementAnswer.Refuse
        val store = NativeAccountStore(database, token, primitives, shared = shared)
        // It came from the new device, which signed it too: no row of what is left goes to it.
        // The store records its person ([NativePeers.recordPerson]).
        val device = added.deviceAdd.statement.id
        val answer = store.takeStatement(added.deviceAdd.bytes, now, from = device)
        if (answer == StatementAnswer.Take) {
            NativeAccountRows(database, store, primitives).rebuildAfterStatements(now, listOf(device))
        }
        return answer
    }

    // ---------------------------------------------------------------- the device that is added

    /** Wrap the joining person's secrets outside the vault lock. Only an invitation makes a new kit. */
    fun token(
        joined: PairingEnd.Install,
        keys: NativeDeviceKeys,
        guest: NativeJoiningPerson?,
        password: String,
    ): NativeAccountToken = token(joined, keys, guest) { purpose, secret ->
        wrapping.wrap(joined.account, joined.person, purpose, password, secret)
    }

    internal fun token(
        joined: PairingEnd.Install,
        keys: NativeDeviceKeys,
        guest: NativeJoiningPerson? = null,
        wrap: (NativeWrapPurpose, ByteArray) -> NativeAccountToken.WrappedSecret,
    ): NativeAccountToken {
        val secrets = when (joined) {
            is PairingEnd.Joined -> joined.secrets
            is PairingEnd.Recovered -> joined.secrets
            is PairingEnd.JoinedAsGuest -> requireNotNull(guest).let { PersonSecrets(it.signingSeed, it.sealingSecret) }
        }
        return crypto.localToken(
            account = joined.account,
            // The history can include statements this reader skips. Inserting each
            // accepted object raises the stored format through requireNativeReader.
            format = installedFormat(joined.deviceAdd.bytes),
            type = joined.type,
            person = joined.person,
            device = joined.deviceAdd.statement.id,
            sealingSecret = secrets.sealingSecret,
            signingSeed = wrap(NativeWrapPurpose.SigningSeed, secrets.signingSeed),
            kitCode = if (joined is PairingEnd.JoinedAsGuest) {
                wrap(NativeWrapPurpose.KitCode, requireNotNull(guest).kitCode)
            } else {
                null
            },
            deviceSeed = keys.signingSeed,
            sessionSecret = keys.sessionSecret,
        )
    }

    /** Install the history, device, and flow-specific records in the caller's transaction, then rebuild once. */
    fun install(
        database: Database,
        token: NativeAccountToken,
        joined: PairingEnd.Install,
        now: Instant,
        firstPeer: Id? = null,
    ): NativeAccountStore {
        val store = installStatements(database, token, joined.statements, joined.deviceAdd, now, firstPeer)
        when (joined) {
            is PairingEnd.Joined -> Unit

            is PairingEnd.JoinedAsGuest -> {
                // A name record of a later format leaves the person unnamed.
                if (NameRecords(primitives).read(joined.nameRecord) is Read.Ok) {
                    store.storeNameRecord(joined.nameRecord)
                }
                check(store.storeRecoveryBox(joined.recoveryBox)) { "The person's recovery box does not check." }
            }

            is PairingEnd.Recovered -> {
                // Keep only readable boxes that check, including one for the restored person.
                joined.boxes.forEach { store.storeRecoveryBox(it.toByteArray()) }
                check(store.keepsRecoveryBox(joined.person)) { "The person's recovery box is not kept." }
            }
        }
        NativeAccountRows(database, store, primitives).rebuildAdaptive(now)
        return store
    }

    // ---------------------------------------------------------------- the device that joins

    /**
     * Draws the secrets of the person a device that joins an account makes before it pairs.
     * The caller closes them.
     */
    fun newJoiningPerson(): NativeJoiningPerson = crypto.newSecrets(GUEST_SECRET_COUNT) { (signing, sealing, kit) ->
        NativeJoiningPerson(signing, sealing, kit)
    }

    /**
     * The `account` row of [token], the protocol's state, the [statements] of a pairing and the
     * device's own [deviceAdd], each taken by the module's rules as an arriving statement is, the
     * keys their keyboxes hold for the person, and the person of each device whose `deviceAdd` it
     * takes ([NativePeers.recordPerson]); no row of the app yet.
     *
     * A statement that does not read, one of a later format that the module's reader kept as
     * bytes among them, is left out, as an arrival leaves it out and as the device that shows a
     * code refuses it ([NativeAccountStore.takeStatement]): nothing is stored of it. The
     * account's `genesis`, the person's own maker statement (its `personAdd`, or the `genesis`
     * of the host) and the device's own `deviceAdd` must be taken, or nothing is installed.
     *
     * Of what is left in the mailbox, rows are written only
     * for what this device signed itself: its own `deviceAdd`. The [statements] the device that
     * showed the code sent are what it holds: it leaves them where they are owed, as every device
     * that took them does, and a device that lacks one is handed it by a session, or shows so in
     * the ends of an item it leaves this one, which writes its row then (`NativeMailboxLeave.shown`).
     */
    private fun installStatements(
        database: Database,
        token: NativeAccountToken,
        statements: List<PublicBytes>,
        deviceAdd: FinishedStatement,
        now: Instant,
        firstPeer: Id?,
    ): NativeAccountStore {
        database.accountQueries.insert(accountId = token.id, data = token)
        database.nativeAccountStateQueries.insert(accountId = token.id, rowsModel = 0L)
        val store = NativeAccountStore(database, token, primitives)

        // Only keep positions and the rules' typed values. The snapshot stays sealed until commit.
        fun readAt(at: Int): StatementObject? {
            val bytes = if (at == statements.size) deviceAdd.bytes else statements[at].toByteArray()
            return (statementCodec.read(bytes) as? Read.Ok)?.value
        }
        val positions = LinkedHashMap<Id, Int>()
        for (at in 0..statements.size) {
            readAt(at)?.let { positions.getOrPut(it.id) { at } }
        }
        val history = statements as? PairingHistory
        val checks = HashMap<Id, StatementSignatures?>()
        val typed = positions.map { (id, at) ->
            val read = checkNotNull(readAt(at))
            val checked = history?.checked(store.account.host, id)
            // A fresh deviceAdd and any unverified object still need the ordinary checks.
            val made = checked?.let { read.toStatement(it) to it }
                ?: checkNotNull(store.typedStatement(read, listOfNotNull(positions[read.by]?.let(::readAt)))) {
                    "A statement of the pairing is not the account's."
                }
            checks[id] = made.second
            made.first
        }
        check(store.device == deviceAdd.statement.id)
        val taken = takeStatements(store, typed)
        store.recordInstallation(taken, now, firstPeer) { id ->
            checkNotNull(readAt(positions.getValue(id))) to checks[id]
        }
        val held = store.statements().statements
        check(store.account.host in held) { "The rules do not take the account's genesis." }
        check(Id.parseHex(token.person) in held) { "The rules do not take the person's own statement." }
        return store
    }
}
