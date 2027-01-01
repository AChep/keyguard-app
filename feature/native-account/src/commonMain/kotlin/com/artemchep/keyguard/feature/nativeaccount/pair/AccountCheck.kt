package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementTable
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.personKeys
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee

/**
 * The account a new device is added to, as its statements show it.
 *
 * @property minimum the account's minimum version by those statements.
 */
internal class CheckedAccount(
    val type: AccountType,
    val acct: Id,
    val person: Id,
    val keys: PersonKeys,
    val minimum: ULong,
    val checks: Map<Id, StatementSignatures>,
)

/**
 * "B then checks the statements: `genesis` hashes to the account; A's `deviceAdd` counts and
 * holds the key A used in the handshake", by this module's own rules:
 * every statement reads and carries usable keys, the first is a `genesis` and the account is
 * its id, every other is of that account, each signature whose key is there checks, and the
 * statements are taken one by one as `account.takeStatement` takes each, in one table
 * ([StatementTable]). Of those taken, a `deviceAdd` whose `sessionKey` holds the key the
 * existing device used must be active by the account's state.
 *
 * A new device does not join an account it is too old for: where no
 * statement is malformed but one waits, each check fails with [PairingFailure.BelowMinimum].
 * Once the statements have been taken, an incomplete cut fails as [PairingFailure.BadStatements]
 * before the account's minimum version is checked.
 */
internal class AccountCheck(primitives: Primitives) {
    private val signatures = Signatures(primitives)

    /** What the last check looked at as it took the statements: [StatementTable.visited]. */
    var visited: Long = 0L
        private set

    sealed interface Result {
        class Checked(val account: CheckedAccount) : Result

        class Failed(val failure: PairingFailure) : Result
    }

    /**
     * Flow 1's checks, over [statements], the account's as the existing device sent them, each
     * read as it arrived, and [memberKey], the key that device used in the handshake: see the class.
     */
    @Suppress("ReturnCount") // Each check of the statements ends the pairing.
    fun check(
        statements: List<Read<StatementObject>>,
        memberKey: PublicBytes,
    ): Result {
        if (waits(statements)) return failed(PairingFailure.BelowMinimum)
        val read = read(statements) ?: return failed(PairingFailure.BadStatements)
        val held = take(read.account, read.objects, read.checked, read.account.host)
        held.state.refusal()?.let { return failed(it) }
        val shower = shower(read.objects, held, memberKey) ?: return failed(PairingFailure.NotADevice)
        val keys = read.makers[shower.by]?.keys ?: return failed(PairingFailure.NotADevice)
        return Result.Checked(
            CheckedAccount(
                type = read.account.type,
                acct = read.account.host,
                person = shower.by,
                keys = keys,
                minimum = held.state.minimumVersion,
                checks = read.checked,
            ),
        )
    }

    /**
     * Flow 2's checks on the invitee's device, over
     * [statements], the account's as the host's device sent them, each read as it arrived, and
     * [personAdd], judged by the module's rules from the new person's point of view: the
     * statements are one account's as [check] judges them, and the first is [genesis], the one
     * of message 1; the `personAdd` is of that account, by the host, signed with the key in
     * `genesis`, and carries exactly the [invitee]'s keys and kit; [nameRecord], the id of the
     * name record that came with it, is its `name`; once all are taken, the `personAdd` counts
     * and the person it makes is active; and a `deviceAdd` of the host that counts and is
     * active holds [showerKey], the key the host's device used in the handshake. That
     * `deviceAdd` is looked for among the host's alone, so that another person's that repeats
     * the key hides nothing.
     *
     * @param statements each statement read: none malformed; one that waits fails the check as
     * [PairingFailure.BelowMinimum], and so do statements that give a minimum above this build.
     * @return the holdings of the new person, with no device yet, or why it fails.
     */
    // Each check of flow 2 ends the pairing.
    @Suppress("LongParameterList", "ReturnCount", "CyclomaticComplexMethod")
    fun checkInvite(
        statements: List<Read<StatementObject>>,
        genesis: Id,
        personAdd: StatementObject,
        nameRecord: Id,
        invitee: Invitee,
        showerKey: PublicBytes,
    ): InviteResult {
        if (waits(statements)) return InviteResult.Failed(PairingFailure.BelowMinimum)
        val read = read(statements)
        if (read == null || read.account.host != genesis) return InviteResult.Failed(PairingFailure.BadStatements)
        val fields = personAdd.fields.kind as? PersonAddFields
        if (fields == null || personAdd.fields.common.acct != genesis || !signatures.hasUsableKeys(personAdd)) {
            return InviteResult.Failed(PairingFailure.BadStatements)
        }
        val asGiven = Invitee(fields.signKey, fields.sealKey, fields.kit, fields.pqSignKey) == invitee
        if (!asGiven) return InviteResult.Failed(PairingFailure.NotAsGiven)
        val hostKey = read.makers[genesis]?.keys?.publicKey ?: return InviteResult.Failed(PairingFailure.BadStatements)
        val found = signatures.checkStatement(personAdd, hostKey)
        if (personAdd.by != genesis || !found.person) return InviteResult.Failed(PairingFailure.BadSignature)
        if (nameRecord != fields.name) return InviteResult.Failed(PairingFailure.NameMismatch)
        val person = personAdd.id
        val objects = read.objects
        val checked = read.checked + (person to found)
        val held = take(read.account, objects, checked, person, personAdd)
        held.state.refusal()?.let { return InviteResult.Failed(it) }
        if (person !in held.statements || held.state.people[person] != true) {
            return InviteResult.Failed(PairingFailure.BadStatements)
        }
        shower(objects, held, showerKey, of = genesis) ?: return InviteResult.Failed(PairingFailure.NotADevice)
        return InviteResult.Checked(held, person, checked)
    }

    /** What [checkInvite] gives. */
    sealed interface InviteResult {
        /** The [holdings] of the new [person], every statement taken, with no device. */
        class Checked(
            val holdings: StatementsHeld,
            val person: Id,
            val checks: Map<Id, StatementSignatures>,
        ) : InviteResult

        class Failed(val failure: PairingFailure) : InviteResult
    }

    /**
     * Flow 3's checks of the account on the new device, over [statements], the account's as the
     * helping device sent them, each read as it arrived: they are one account's as [check] judges
     * them, of a shareable account ([PairingFailure.PrivateAccount] otherwise: a kit restores
     * nothing in a private one); and, once all are taken, a `deviceAdd` that counts and is active,
     * of anyone in the account, holds [showerKey], the key the helping device used in the
     * handshake.
     *
     * @param statements each statement read: none malformed; one that waits fails the check as
     * [PairingFailure.BelowMinimum], and so do statements that give a minimum above this build.
     * @return the host's holdings with no device and the original statements that make the
     * people a box may restore, indexed by id, or why the check failed.
     */
    @Suppress("ReturnCount") // Each check of flow 3 ends the pairing.
    fun checkRecover(
        statements: List<Read<StatementObject>>,
        showerKey: PublicBytes,
    ): RecoverResult {
        if (waits(statements)) return RecoverResult.Failed(PairingFailure.BelowMinimum)
        val read = read(statements) ?: return RecoverResult.Failed(PairingFailure.BadStatements)
        if (read.account.type != AccountType.Shareable) return RecoverResult.Failed(PairingFailure.PrivateAccount)
        val held = take(read.account, read.objects, read.checked, read.account.host)
        held.state.refusal()?.let { return RecoverResult.Failed(it) }
        shower(read.objects, held, showerKey) ?: return RecoverResult.Failed(PairingFailure.NotADevice)
        return RecoverResult.Checked(held, read.makers, read.checked)
    }

    /** The exact sending device and person must both be active in this signed history. */
    @Suppress("ReturnCount") // Stop at the first failed history check, as in checkRecover.
    fun linked(
        statements: List<Read<StatementObject>>,
        sender: LinkedSender,
    ): RecoverResult {
        if (waits(statements)) return RecoverResult.Failed(PairingFailure.BelowMinimum)
        val read = read(statements) ?: return RecoverResult.Failed(PairingFailure.BadStatements)
        if (read.account != sender.account) return RecoverResult.Failed(PairingFailure.BadStatements)
        val held = take(read.account, read.objects, read.checked, sender.person)
        held.state.refusal()?.let { return RecoverResult.Failed(it) }
        if (!held.state.isActiveDeviceOf(sender.device, sender.person)) {
            return RecoverResult.Failed(PairingFailure.NotADevice)
        }
        return RecoverResult.Checked(held, read.makers, read.checked)
    }

    /** What [checkRecover] and [linked] give. */
    sealed interface RecoverResult {
        /** The [holdings] of the account, and the original [makers] indexed by person. */
        class Checked(
            val holdings: StatementsHeld,
            val makers: Map<Id, Maker>,
            val checks: Map<Id, StatementSignatures>,
        ) : RecoverResult

        class Failed(val failure: PairingFailure) : RecoverResult
    }

    /**
     * None of [read] is malformed and one waits: this build cannot read the account whole
     * (Malformed comes before waiting).
     */
    private fun waits(read: List<Read<StatementObject>>): Boolean =
        read.any { it == Read.Waits } && read.none { it is Read.Malformed }

    /** The statements, each [read], as one account's (see the class), or null where they are not. */
    @Suppress("ReturnCount") // Each check of the statements.
    private fun read(read: List<Read<StatementObject>>): ReadAccount? {
        val genesis = (read.firstOrNull() as? Read.Ok)?.value
        val genesisFields = genesis?.fields?.kind as? GenesisFields ?: return null
        val acct = genesis.id
        // Keep offsets into the sealed history. In particular a personAdd can be as large as
        // any other object. The signature and ordering passes need only one decoded row at once.
        val objects = indexed(read.size) { (read[it] as Read.Ok).value }
        val makers = mutableMapOf<Id, Maker>()
        read.forEachIndexed { index, result ->
            val statement = (result as? Read.Ok)?.value ?: return null
            val kind = statement.fields.kind
            if (index > 0 && (kind is GenesisFields || statement.fields.common.acct != acct)) return null
            if (!signatures.hasUsableKeys(statement)) return null
            if (kind is GenesisFields || kind is PersonAddFields) {
                makers[statement.id] = Maker { objects[index] }
            }
        }
        val checked = checkSignatures(objects, makers) ?: return null
        return ReadAccount(Account(acct, genesisFields.type), objects, makers, checked)
    }

    private fun AccountState.refusal(): PairingFailure? = when {
        pendingCuts.isNotEmpty() -> PairingFailure.BadStatements
        belowMinimum -> PairingFailure.BelowMinimum
        else -> null
    }

    /**
     * Of those [held], a `deviceAdd` that is active and whose `sessionKey` holds [showerKey]; by
     * the person [of] alone, where given.
     */
    private fun shower(
        objects: List<StatementObject>,
        held: StatementsHeld,
        showerKey: PublicBytes,
        of: Id? = null,
    ): StatementObject? = objects.firstOrNull { statement ->
        val kind = statement.fields.kind as? DeviceAddFields
        kind != null && (of == null || statement.by == of) &&
            statement.id in held.statements && held.state.isActive(statement.id) &&
            kind.sessionKey.x25519Half() == showerKey
    }

    private class ReadAccount(
        val account: Account,
        val objects: List<StatementObject>,
        val makers: Map<Id, Maker>,
        val checked: Map<Id, StatementSignatures>,
    )

    /**
     * Index successful checks by the hash of the signed bytes. Flow 1 drops parsed objects
     * before the password prompt. Leave a missing signer for installation to check.
     */
    private fun checkSignatures(
        objects: List<StatementObject>,
        makers: Map<Id, Maker>,
    ): Map<Id, StatementSignatures>? = buildMap {
        var signer: Id? = null
        var key: PersonPublicKey? = null
        for (statement in objects) {
            val found = if (statement.fields.kind is GenesisFields) {
                signatures.checkGenesis(statement)
            } else {
                if (statement.by != signer) {
                    key = makers[statement.by]?.keys?.publicKey
                    signer = statement.by
                }
                signatures.checkStatement(statement, key ?: continue)
            }
            if (!found.person || (statement.fields.kind is DeviceAddFields && !found.device)) return null
            put(statement.id, found)
        }
    }

    /**
     * Takes the statements in an order that lets each find what it needs: `genesis`, the
     * persons, then by `n`; as the device of [person] would.
     */
    private fun take(
        account: Account,
        objects: List<StatementObject>,
        checked: Map<Id, StatementSignatures>,
        person: Id,
        added: StatementObject? = null,
    ): StatementsHeld {
        val compact = objects.mapNotNullTo(mutableListOf()) {
            if (it.id == added?.id) null else it.toStatement(checked[it.id])
        }
        if (added != null) compact += added.toStatement(checked[added.id])
        compact.sortWith(compareBy<Statement>({ it !is Genesis }, { it !is PersonAdd }, { it.base.n }))
        val table = StatementTable(account, person)
        val waiting = compact.filter { table.take(it) == StatementAnswer.Wait }
        waiting.forEach { table.take(it) }
        visited = table.visited
        return StatementsHeld.of(table.holdings())
    }

    private fun failed(failure: PairingFailure) = Result.Failed(failure)
}

/** Loads the person's statement on demand so a pairing need not keep every decoded statement. */
internal class Maker(private val get: () -> StatementObject) {
    val statement: StatementObject get() = get()
    val keys: PersonKeys get() = checkNotNull(statement.personKeys())
}
