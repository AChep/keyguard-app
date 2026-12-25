package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.CreatedCollection
import com.artemchep.keyguard.feature.nativeaccount.write.NewAccount
import com.artemchep.keyguard.feature.nativeaccount.write.NewAccountSecrets
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import kotlin.io.encoding.Base64
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The bytes of each secret the caller draws for a new account. */
private const val SECRET_SIZE = 32
private const val DRAFT_SECRET_COUNT = 5

/** The bytes of a local id. */
private const val LOCAL_ID_SIZE = 16

/**
 * A new account, made whole outside the lock: the objects
 * the protocol module's writer made, in the order they are stored, and the secrets the caller
 * drew. [close] wipes every secret.
 *
 * @property type the account's type, which its `genesis` says.
 * @property created the first collection's `create`, and its key's secret: a private account's
 * only; a shareable account opens with none.
 */
class NativeAccountDraft(
    val account: NewAccount,
    val created: CreatedCollection?,
    val secrets: NewAccountSecrets,
    val type: AccountType = AccountType.Private,
) : AutoCloseable {
    override fun close() {
        secrets.personSigningSeed.fill(0)
        secrets.sealingSecret.fill(0)
        secrets.kitCode.fill(0)
        secrets.deviceSigningSeed.fill(0)
        secrets.deviceSessionSecret.fill(0)
        created?.key?.secret?.fill(0)
    }

    override fun toString(): String = "NativeAccountDraft(account=${account.account}, type=$type)"
}

/**
 * Makes new accounts, private or shareable: the objects, by the
 * protocol module's writer, outside the lock; the token, with the signing seed and the kit's
 * code wrapped under the app password; and, inside the caller's transaction, every row.
 */
class NativeAccountFactory(
    private val crypto: NativeAccountCrypto,
    private val wrapping: NativeKeyWrapping,
) {
    val primitives = Primitives(crypto)

    private val writer = StatementWriter(primitives)

    /**
     * Draws the five secrets of a new account of [type] and has the writer make its objects:
     * `genesis` with the type, the name record's hash and the kit's commitment, the name record,
     * the recovery box, this device's `deviceAdd` with both signatures, and, for a private
     * account, the first collection's `create` with the host's keybox. A shareable account opens
     * with no collection. The `deviceAdd` carries this device's [label] and
     * [platform], where given. The caller closes the draft.
     *
     * @throws IllegalArgumentException where [name] is longer than 256 bytes as UTF-8, or
     * [label] or [platform] longer than 256 or 32.
     */
    fun draft(
        name: String,
        type: AccountType = AccountType.Private,
        label: String? = null,
        platform: String? = null,
    ): NativeAccountDraft = crypto.newSecrets(DRAFT_SECRET_COUNT) { draws ->
        val seeds = draws.iterator()
        val secrets = NewAccountSecrets(
            personSigningSeed = seeds.next(),
            sealingSecret = seeds.next(),
            kitCode = seeds.next(),
            deviceSigningSeed = seeds.next(),
            deviceSessionSecret = seeds.next(),
        )
        val person = nativePersonSigningKey(primitives, secrets.personSigningSeed)
        val device = nativeDeviceSigningKey(primitives, secrets.deviceSigningSeed)
        val made = when (val signed = writer.newAccount(type, name, secrets, person, device, label, platform)) {
            is Signed.Done -> signed.value

            is Signed.Refused -> {
                require(signed.reason != StatementRefusal.NameTooLong) { "The name is longer than 256 bytes." }
                require(signed.reason != StatementRefusal.LabelTooLong) { "The device's label is too long." }
                error("The writer refused a new account: ${signed.reason}.")
            }
        }
        val genesis = (Statements(primitives).read(made.genesis.bytes) as Read.Ok)
            .value.fields.kind as GenesisFields
        val signer = PersonSigner(person, genesis.signKey, genesis.sealKey, genesis.pqSignKey)
        val holdings = listOf(made.genesis, made.deviceAdd).fold(emptyHoldings(made, type)) { holdings, finished ->
            val taken = takeStatement(holdings, finished.statement)
            check(taken.answer == StatementAnswer.Take) {
                "The rules do not take the account's own statement: ${taken.answer}."
            }
            taken.holdings
        }
        val created = if (type == AccountType.Private) {
            when (val signed = writer.create(StatementsHeld.of(holdings), signer, made.genesis.bytes)) {
                is Signed.Done -> signed.value
                is Signed.Refused -> error("The writer refused the first collection: ${signed.reason}.")
            }
        } else {
            null
        }
        NativeAccountDraft(made, created, secrets, type)
    }

    /**
     * The token of [draft]: its ids, the format, the sealing secret and the device's
     * own keys as they are, and the signing seed and the kit's code wrapped under [password].
     * Argon2id runs twice: never under the lock.
     */
    fun token(
        draft: NativeAccountDraft,
        password: String,
    ): NativeAccountToken {
        val account = draft.account.account
        val wrap = { purpose: NativeWrapPurpose, secret: ByteArray ->
            wrapping.wrap(account, account, purpose, password, secret)
        }
        return crypto.localToken(
            account = account,
            type = draft.type,
            format = installedFormat(draft.account.genesis.bytes),
            person = account,
            device = draft.account.device,
            sealingSecret = draft.secrets.sealingSecret,
            signingSeed = wrap(NativeWrapPurpose.SigningSeed, draft.secrets.personSigningSeed),
            kitCode = wrap(NativeWrapPurpose.KitCode, draft.secrets.kitCode),
            deviceSeed = draft.secrets.deviceSigningSeed,
            sessionSecret = draft.secrets.deviceSessionSecret,
        )
    }

    /**
     * Writes the account of [draft] with its [token], inside the caller's one transaction:
     * the `account` row, the state row, each statement taken by the module's own taking rule
     * in order, the name record, the recovery box, the collection's key where there is a
     * collection, and then every row by a rebuild. A statement the rule does not take fails
     * it all.
     */
    fun install(
        database: Database,
        token: NativeAccountToken,
        draft: NativeAccountDraft,
        now: Instant,
    ): NativeAccountStore {
        database.accountQueries.insert(accountId = token.id, data = token)
        database.nativeAccountStateQueries.insert(accountId = token.id, rowsModel = 0L)
        val store = NativeAccountStore(database, token, primitives)
        val made = draft.account
        listOfNotNull(made.genesis, made.deviceAdd, draft.created?.statement).forEach { statement ->
            val answer = store.takeStatement(statement.bytes, now)
            check(answer == StatementAnswer.Take) { "The rules do not take the account's own statement: $answer." }
        }
        store.storeNameRecord(made.nameRecord)
        check(store.storeRecoveryBox(made.recoveryBox)) { "The account's recovery box does not check." }
        draft.created?.let { created ->
            store.storeKey(
                collection = created.statement.statement.id,
                keyId = created.key.id,
                secret = created.key.secret,
            )
        }
        NativeAccountRows(database, store, primitives).rebuild(now)
        return store
    }

    private fun emptyHoldings(
        made: NewAccount,
        type: AccountType,
    ) = Holdings(
        account = Account(made.account, type),
        person = made.account,
        device = made.device,
        statements = emptyMap(),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )
}

/** The collection a new private account was made with: the id of its `create`. */
val NativeAccountDraft.collection: Id get() = checkNotNull(created) { "A shareable account opens with no collection." }
    .statement.statement.id

/** Transfer all the draws to one owner together. A failed draw or constructor leaves them here to wipe. */
internal inline fun <T> NativeAccountCrypto.newSecrets(
    count: Int,
    make: (List<ByteArray>) -> T,
): T {
    val secrets = ArrayList<ByteArray>(count)
    var handed = false
    try {
        repeat(count) { secrets.add(randomBytes(SECRET_SIZE)) }
        return make(secrets).also { handed = true }
    } finally {
        if (!handed) {
            for (index in secrets.indices) secrets[index].fill(0)
        }
    }
}

/** A local vault token for a newly created or paired account. Only a newly made person has a kit to wrap. */
@Suppress("LongParameterList") // The identities, wrapped secrets and keys stored in one token.
internal fun NativeAccountCrypto.localToken(
    account: Id,
    format: ULong,
    type: AccountType,
    person: Id,
    device: Id,
    sealingSecret: ByteArray,
    signingSeed: NativeAccountToken.WrappedSecret,
    kitCode: NativeAccountToken.WrappedSecret?,
    deviceSeed: ByteArray,
    sessionSecret: ByteArray,
): NativeAccountToken = NativeAccountToken(
    id = Uuid.fromByteArray(randomBytes(LOCAL_ID_SIZE)).toString(),
    account = account.toString(),
    type = when (type) {
        AccountType.Private -> NativeAccountToken.Type.Private
        AccountType.Shareable -> NativeAccountToken.Type.Shareable
    },
    person = person.toString(),
    device = device.toString(),
    format = format,
    sealingSecret = Base64.encode(sealingSecret),
    signingSeed = signingSeed,
    kitCode = kitCode,
    deviceKeys = NativeAccountToken.DeviceKeys.InVault(
        signingSeed = Base64.encode(deviceSeed),
        sessionSecret = Base64.encode(sessionSecret),
    ),
)
