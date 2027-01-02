@file:Suppress("ReturnCount") // A lookup stops at the first thing the device does not hold or cannot read.

package com.artemchep.keyguard.provider.nativeaccount.store

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.nativeaccount.GetHeaderForPayload
import com.artemchep.keyguard.data.nativeaccount.GetNamingChain
import com.artemchep.keyguard.data.nativeaccount.GetRebuildItem
import com.artemchep.keyguard.data.nativeaccount.GetSmallHeldPayloads
import com.artemchep.keyguard.data.nativeaccount.NativeEntry
import com.artemchep.keyguard.data.nativeaccount.NativeStatement
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.mayRead
import com.artemchep.keyguard.feature.nativeaccount.account.privatePartOf
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOf
import com.artemchep.keyguard.feature.nativeaccount.chain.collectionOfAuth
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.DeclaredKey
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.KeySecret
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadMatch
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.ReadKeybox
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.RenameFields
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.WhatFields
import com.artemchep.keyguard.feature.nativeaccount.codec.WorkingKeys
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedHeader
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.blobWriter
import com.artemchep.keyguard.feature.nativeaccount.give.privatePartOfHeader
import com.artemchep.keyguard.feature.nativeaccount.give.withHeadersBeside
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.keep.CollectionParts
import com.artemchep.keyguard.feature.nativeaccount.keep.ErasingRow
import com.artemchep.keyguard.feature.nativeaccount.keep.UtcDay
import com.artemchep.keyguard.feature.nativeaccount.keep.lossBy
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesKeys
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.PlannedChange
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobKeptByRule
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobSizeFits
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptIds
import com.artemchep.keyguard.provider.nativeaccount.requireNativeReader
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/**
 * The protocol's tables of one native account, inside the caller's
 * transaction: build one for each transaction, under the vault's lock, and drop it after.
 *
 * It is [Questions]: each question is one indexed query, and a header's typed value is made
 * from its columns and its stored `what`, opening nothing again. It loads everything as
 * [Holdings] for a rebuild, stores what is received with what is recorded beside it, keeps
 * the collection keys and gives the working keys to whoever opens a `what` or a payload, and
 * draws the rows' revisions from the account's one count.
 *
 * It holds secrets only for the call that needs them, and wipes them.
 *
 * With [shared], its first read of the statements takes the vault's snapshot of the account at
 * the state number it reads in its transaction, or loads them and publishes what it loaded once
 * that transaction commits ([NativeStatementSnapshots]). A store with [shared] lives in the one
 * transaction whose callbacks [shared] holds, and is never used after it.
 */
// The store answers the module's questions and writes what it is told: one class for the
// protocol's tables of one account, as the storage document has them.
@Suppress("TooManyFunctions", "LargeClass")
class NativeAccountStore(
    private val database: Database,
    private val token: NativeAccountToken,
    private val primitives: Primitives,
    internal val checkActive: () -> Unit = {},
    private val shared: NativeSnapshotUse? = null,
) : GiveQuestions {
    /** The account's local id: the `accountId` of every row. */
    val accountId: String = token.id

    val account: Account = Account(
        host = Id.parseHex(token.account),
        type = when (token.type) {
            NativeAccountToken.Type.Private -> AccountType.Private
            NativeAccountToken.Type.Shareable -> AccountType.Shareable
        },
    )

    /** This device's person. */
    val person: Id = Id.parseHex(token.person)

    /** This device's `deviceAdd`, null where the vault was put back without the device's keys. */
    val device: Id? = token.device?.let(Id::parseHex)

    /**
     * `true` where the token names this device's `deviceAdd` and holds its keys: a device that
     * is not enrolled erases nothing by the clock.
     */
    val isEnrolled: Boolean = token.device != null && token.deviceKeys != null

    /** This registration's local choice to leave changes on the relay. */
    internal val relayStorage: Boolean get() = token.relayStorage

    private val statementCodec = Statements(primitives)
    private val entryCodec = Entries(primitives)
    private val signatures = Signatures(primitives)
    private val keyCodec = CollectionKeys(primitives)
    private val nameCodec = NameRecords(primitives)
    internal val vaultIcons = NativeVaultIcons(database, this, primitives)
    private val kit = RecoveryKit(primitives)

    private val statementQueries = database.nativeStatementQueries
    private val entryQueries = database.nativeEntryQueries
    private val payloadQueries = database.nativePayloadQueries

    /**
     * The statements, as they were last read: after each change to them, what a read gives then,
     * worked out from the rows it wrote ([carried]). A new value each time, never changed.
     */
    private var held: StatementsHeld? = null

    /** The giver's state of [held], made once for it ([giverState]). */
    private var heldState: GiverState? = null

    /**
     * The statements read from their bytes, by id: the codec's view keeps their keys. A load fills
     * it; a snapshot taken does not, and each is then read from its row when asked for ([objectOf]).
     */
    private val objects = mutableMapOf<Id, StatementObject>()

    /** The record statements read one by one from their rows in this store ([recordObjectOf]). */
    private var recordPointReads = 0

    /** Whether the record statements this store lacked were read at once ([recordObjectOf]). */
    private var recordsRead = false

    /** The id of the private part's key of each `auth`, which a header's `gen` is compared with. */
    private val privatePartKeyIds = mutableMapOf<Id, Id>()

    /**
     * Each header's signature as checked under the key of the `deviceAdd` of its `dev`, by the
     * header's id ([checkEntry]). Both ids are hashes of the bytes, the key and the signature
     * among them: the same id checks the same, whether that `deviceAdd` is held or came beside.
     */
    private val entryChecks = HashMap<Id, Boolean>()

    /** What is still to be left in the mailbox: written where an object is stored ([toLeave]). */
    private val outbox = NativeOutbox(database, accountId)

    /** What this device recorded of the other devices: their persons. */
    private val peers = NativePeers(database, accountId)

    /** The active devices [toLeave] writes rows for, with the giver's state they were worked out from. */
    private var leaveTo: Pair<GiverState, List<Id>?>? = null

    // ---------------------------------------------------------------- the questions

    /**
     * One session keeps one parsed statement snapshot for file checks. Read the number under
     * the vault lock in the same transaction as the listing. Each call uses a fresh store,
     * so no token, payload, grant decision or file row survives through this cache.
     */
    internal class BlobStatements(private val accountId: String) {
        private var number: Long? = null
        private var giver: GiverState? = null
        private var listings = BlobListings()

        fun load(store: NativeAccountStore): Long {
            check(store.accountId == accountId)
            val current = store.stateNumber()
            val previous = giver
            if (current == number && previous != null && previous.statements.matches(store)) {
                store.held = previous.statements
                store.heldState = previous
            } else {
                giver = store.giverState()
                number = current
                listings = BlobListings()
            }
            store.listings = listings
            return current
        }

        private fun StatementsHeld.matches(store: NativeAccountStore): Boolean =
            account == store.account && person == store.person && device == store.device
    }

    override fun statements(): StatementsHeld = held ?: firstStatements()

    /**
     * The statements, read first in this store: without [shared], loaded. With it, the number
     * of the state is read first, then the vault's snapshot of the account at that number is
     * taken; where there is none, they are loaded right after that read, and what was loaded is
     * published at that number once the transaction commits, where nothing raised it meanwhile.
     */
    private fun firstStatements(): StatementsHeld {
        val use = shared ?: return loadStatements().also { held = it }
        val number = stateNumber()
        use.snapshots.take(this, number)?.let { giver ->
            if (use.snapshots.verify) verifyTaken(giver)
            held = giver.statements
            heldState = giver
            return giver.statements
        }
        val loaded = loadStatements()
        // What is published is this value, made of this load alone: never one carried after a write.
        val candidate = GiverState.of(loaded, primitives)
        held = loaded
        heldState = candidate
        // The hook keeps what it reads with, never this store: its token and decoded statements
        // go with the store, also where an outer transaction commits much later.
        val states = database.nativeAccountStateQueries
        val accountId = accountId
        use.snapshots.publishAfterCommit(
            transaction = use.transaction,
            accountId = accountId,
            account = account,
            person = person,
            device = device,
            number = number,
            candidate = candidate,
        ) {
            states.getByAccountId(accountId).executeAsOneOrNull()?.stateNumber
        }
        return loaded
    }

    /** TEST ONLY: [taken], the snapshot taken, is what a store of its own loads now. */
    private fun verifyTaken(taken: GiverState) {
        val fresh = NativeAccountStore(database, token, primitives).giverState()
        check(sameSnapshot(taken, fresh)) { "The snapshot of $accountId differs from its statements." }
    }

    /**
     * The giver's state of [statements] (`give.GiverState`): one for each time they are read, made
     * once and shared by every hand-over and mailbox question asked of them, and by every peer's
     * view. A change to the statements drops it with them; a store lives for one transaction.
     */
    override fun giverState(): GiverState {
        val statements = statements()
        heldState?.takeIf { it.statements === statements }?.let { return it }
        return GiverState.of(statements, primitives).also { heldState = it }
    }

    override fun header(id: Id): HeldHeader? = entryQueries
        .getByEntryId(accountId, id.toByteArray())
        .executeAsOneOrNull()
        ?.let(::heldHeader)

    override fun following(id: Id): List<HeldHeader> = entryQueries
        .getByPrev(accountId, id.toByteArray())
        .executeAsList()
        .mapNotNull(::heldHeader)

    override fun naming(id: Id): List<HeldHeader> = entryQueries
        .getNaming(accountId, id.toByteArray())
        .executeAsList()
        .mapNotNull(::heldHeader)

    override fun chain(chain: ChainId): List<HeldHeader> = entryQueries
        .getByChain(accountId, chain.device.toByteArray(), chain.auth.toByteArray())
        .executeAsList()
        .mapNotNull(::heldHeader)

    /** Header and payload metadata of one item in the current transaction, without sealed bytes. */
    internal fun itemRows(item: ItemKey): List<GetRebuildItem> = entryQueries.getRebuildItem(
        inlineLimit = 0L,
        tryPosition = 0L,
        payloadOffset = 0L,
        accountId = accountId,
        collection = item.collection?.toByteArray(),
        items = listOf(item.item.toByteArray()),
    ).executeAsList()

    override fun item(item: ItemKey): List<HeldHeader> = entryQueries
        .getByItem(accountId, item.collection?.toByteArray(), item.item.toByteArray())
        .executeAsList()
        .mapNotNull(::heldHeader)

    /**
     * A payload that is its header's and that nobody can read is not there for any rule:
     * its fields show as not received, and it replaces nothing.
     */
    override fun payload(entry: Id): PayloadState = when (
        payloadQueries.getStateByEntryId(accountId, entry.toByteArray()).executeAsOneOrNull()
    ) {
        NativePayloadState.HELD -> PayloadState.Held
        NativePayloadState.ERASED -> PayloadState.Erased
        else -> PayloadState.Absent
    }

    // ---------------------------------------------------------------- whole

    /** Everything the device holds of the account, for a rebuild. */
    fun holdings(): Holdings {
        val statements = statements()
        val payloads = mutableSetOf<Id>()
        val erased = mutableSetOf<Id>()
        payloadQueries.getStates(accountId).executeAsList().forEach { row ->
            when (row.state) {
                NativePayloadState.HELD -> payloads += Id.of(row.entryId)
                NativePayloadState.ERASED -> erased += Id.of(row.entryId)
                // Unreadable: as if it were not there.
            }
        }
        return Holdings(
            account = statements.account,
            person = statements.person,
            device = statements.device,
            statements = statements.statements,
            keptBeside = statements.keptBeside,
            headers = heldHeaders().associate { it.header.id to it.header },
            payloads = payloads,
            erased = erased,
            foundVoid = statements.foundVoid,
        )
    }

    /** Every header the device can read, with its facts as the last pass or rebuild left them. */
    fun heldHeaders(): List<HeldHeader> = entryQueries
        .getByAccountId(accountId)
        .executeAsList()
        .mapNotNull(::heldHeader)

    /** The statements alone as holdings, for the rules that read statements only. */
    fun statementHoldings(): Holdings = statementHoldings(statements())

    // ---------------------------------------------------------------- the account's state

    /** The next number of the account's one rising count. */
    fun drawRevision(): Long {
        database.nativeAccountStateQueries.raiseRevision(accountId)
        return state().revision
    }

    /**
     * The number of the account's state: raised by every transaction that takes or drops a
     * statement, records a statement's signature checked ([checkUncheckedSignatures]), or erases
     * a payload ([erasePayload]): what was made to be handed on before it is dropped and made
     * again.
     */
    fun stateNumber(): Long = state().stateNumber

    /** Item shortcuts and comparisons share the same visibility and membership checks. */
    internal fun canReadItems(): Boolean {
        if (!isEnrolled ||
            database.profileQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_?.hidden != false
        ) {
            return false
        }
        val state = giverState().state
        return state.isActiveDeviceOf(device, person) && !state.belowMinimum && state.pendingCuts.isEmpty()
    }

    /** Which version of the build's rows model made the rows. */
    fun rowsModel(): Long = state().rowsModel

    fun recordRowsModel(model: Long) {
        database.nativeAccountStateQueries.updateRowsModel(rowsModel = model, accountId = accountId)
    }

    private fun state() = checkNotNull(
        database.nativeAccountStateQueries.getByAccountId(accountId).executeAsOneOrNull(),
    ) { "The native account has no state row." }

    // ---------------------------------------------------------------- statements

    /**
     * Takes the statement [bytes], received at [receivedAt], by the module's own taking rule
     * (`account.takeStatement`), and records what the rule says: the statement held, kept
     * beside a header, or found void, and the statements it made void. Its signatures are
     * checked where the key is there, and the result is recorded beside it. A statement that
     * does not read, is of another account, or carries a key that is not usable is refused
     * and nothing is recorded.
     */
    fun takeStatement(
        bytes: ByteArray,
        receivedAt: Instant,
        /** The device it came from, which no row is written for; null for this device's own. */
        from: Id? = null,
    ): StatementAnswer {
        val read = (statementCodec.read(bytes) as? Read.Ok)?.value ?: return StatementAnswer.Refuse
        val ofAccount = read.fields.common.acct?.let { it == account.host } ?: (read.id == account.host)
        if (!ofAccount || !signatures.hasUsableKeys(read)) return StatementAnswer.Refuse
        val checked = checkStatement(read)
        val statement = read.toStatement(checked)
        val heldBefore = statements()
        val before = withHeadersBeside(this, statementHoldings(heldBefore), statement)
        val taken = takeStatement(before, statement)
        objects[read.id] = read
        record(before, taken.holdings, statement, checked, receivedAt, from)
        // A loss is fixed here, in the transaction that took the statement, before anything else.
        if (taken.answer == StatementAnswer.Take) {
            lossBy(heldBefore, statement, statements())
                ?.let { NativeKeptCopies(database, this).fix(listOf(it), receivedAt) }
        }
        return taken.answer
    }

    /** Writes the state of every statement that [before] and [after] differ on. */
    @Suppress("LongParameterList") // What changed, the statement, when, and whence.
    private fun record(
        before: Holdings,
        after: Holdings,
        statement: Statement,
        checked: StatementSignatures?,
        receivedAt: Instant,
        from: Id?,
    ) {
        // The statements [before] was made of, as read before this write.
        val heldBefore = held
        val ids = listOf(before, after)
            .flatMapTo(mutableSetOf()) { it.statements.keys + it.keptBeside.keys + it.foundVoid }
            .filter { id -> stateOf(after, id).let { it != null && it != stateOf(before, id) } }
        // What this write changes, read from the rows before any is written: at once where many.
        readObjects(ids)
        val written = mutableListOf<Id>()
        val gained = mutableListOf<Id>()
        ids.forEach { id ->
            val now = checkNotNull(stateOf(after, id))
            written += id
            if (isGained(stateOf(before, id), now)) gained += id
            val bytes = bytesToWrite(id, now)
            if (stateOf(before, id) == null) {
                check(id == statement.id) { "A statement the device did not hold changed." }
                insertStatement(statement, checked, bytes, now, receivedAt)
            } else {
                statementQueries.updateState(
                    state = now,
                    bytes = bytes,
                    accountId = accountId,
                    statementId = id.toByteArray(),
                )
            }
        }
        if (written.isNotEmpty()) {
            database.nativeAccountStateQueries.raiseStateNumber(accountId)
            held = heldBefore?.let { carried(it, written) }
        }
        gained.forEach { toLeave(NativeOutboxKind.STATEMENT, it, from, receivedAt) }
        recordPersons(gained.mapNotNull { after.statements[it] ?: after.keptBeside[it] })
    }

    private fun insertStatement(
        statement: Statement,
        checked: StatementSignatures?,
        bytes: ByteArray?,
        state: String,
        receivedAt: Instant,
    ) {
        if (bytes != null) database.requireNativeReader(accountId, bytes)
        statementQueries.insert(
            NativeStatement(
                accountId = accountId,
                statementId = statement.id.toByteArray(),
                kind = statement.kindName(),
                state = state,
                personSigned = checked?.person.toCheck(),
                deviceSigned = checked?.device?.takeIf { statement is DeviceAdd }.toCheck(),
                receivedAt = receivedAt.toColumn(),
                bytes = bytes,
            ),
        )
    }

    /**
     * The initial, empty-store case of [recordTaken]. The rules have already judged all the
     * statements. Read their originals from the sealed attempt only as each row or key needs it.
     * There are no old boxes, local edits, or previously held statements to merge.
     */
    internal fun recordInstallation(
        taken: StatementsTaken,
        receivedAt: Instant,
        firstPeer: Id?,
        read: (Id) -> Pair<StatementObject, StatementSignatures?>,
    ) {
        val before = statements()
        check(before.statements.isEmpty() && before.keptBeside.isEmpty() && before.foundVoid.isEmpty())
        val after = taken.statements
        val gained = after.statements + after.keptBeside
        val own = checkNotNull(device)
        check(own in after.statements) { "The rules do not take the device's own deviceAdd." }
        (gained.keys + after.foundVoid).forEach { id ->
            val state = checkNotNull(stateOf(after, id))
            val (original, checks) = read(id)
            val bytes = if (state == NativeStatementState.VOID) null else original.toByteArray()
            insertStatement(original.toStatement(checks), checks, bytes, state, receivedAt)
        }
        database.nativeAccountStateQueries.raiseStateNumber(accountId)
        held = after
        val declared = Declarations(taken.taken.map { it.id }) { read(it).first }
        taken.taken.filterIsInstance<CarriesKeys>().forEach {
            val box = read(it.id).first.keyboxOf(person, recordedChecks(it.id))
            if (box != null) openKeybox(box, declared)
        }
        // Rank the inviter before choosing where to leave this device's own enrollment.
        recordPersons(gained.values.toList())
        if (firstPeer != null) peers.prioritize(firstPeer, receivedAt)
        toLeave(NativeOutboxKind.STATEMENT, own, null, receivedAt)
        if (taken.losses.isNotEmpty()) NativeKeptCopies(database, this).fix(taken.losses, receivedAt)
    }

    private fun stateOf(
        holdings: Holdings,
        id: Id,
    ): String? = when (id) {
        in holdings.statements -> NativeStatementState.HELD
        in holdings.keptBeside -> NativeStatementState.BESIDE
        in holdings.foundVoid -> NativeStatementState.VOID
        else -> null
    }

    /**
     * The signatures of [read], checked where the key is there: a
     * `genesis` with the key it carries, any other with the key of the statement that made
     * its `by`. Null where that statement is not held: nothing counts that is not checked.
     */
    private fun checkStatement(read: StatementObject): StatementSignatures? {
        if (read.fields.kind is GenesisFields) return signatures.checkGenesis(read)
        val keys = personPublicKey(read.by) ?: return null
        return signatures.checkStatement(read, keys)
    }

    /**
     * Checks again every statement and every header whose signature is not recorded as
     * checked, where its key is there now, and records the result: the one place to call
     * when a statement arrives that holds a key. A statement it
     * records raises the state's number ([stateNumber]). Returns true if a statement
     * or header gained a signature verdict, which can change more than the arriving items.
     */
    fun checkUncheckedSignatures(): Boolean {
        val heldBefore = held
        val written = mutableListOf<Id>()
        statementQueries.getUnchecked(accountId).executeAsList().forEach { row ->
            val read = objectOf(Id.of(row.statementId), row.bytes) ?: return@forEach
            val checked = checkStatement(read) ?: return@forEach
            statementQueries.updateSignatures(
                personSigned = checked.person.toCheck(),
                deviceSigned = checked.device.takeIf { read.fields.kind is DeviceAddFields }.toCheck(),
                accountId = accountId,
                statementId = row.statementId,
            )
            written += Id.of(row.statementId)
        }
        var changed = written.isNotEmpty()
        // Statements that count now may not have before: what was made of them is made again.
        if (changed) {
            database.nativeAccountStateQueries.raiseStateNumber(accountId)
            held = heldBefore?.let { carried(it, written) }
        }
        entryQueries.getUnchecked(accountId).executeAsList().forEach { row ->
            val read = (entryCodec.read(row.bytes) as? Read.Ok)?.value ?: return@forEach
            val signed = checkEntry(read) ?: return@forEach
            entryQueries.updateSigned(signed = signed.toCheck(), accountId = accountId, entryId = row.entryId)
            changed = true
        }
        return changed
    }

    /**
     * The public signing and sealing keys of [person], as the `genesis` or `personAdd` that made
     * them carries them; null where that statement is not held.
     */
    fun personKeys(person: Id): NativePersonKeys? = when (val kind = objectOf(person)?.fields?.kind) {
        is GenesisFields -> NativePersonKeys(kind.signKey, kind.sealKey, kind.pqSignKey)
        is PersonAddFields -> NativePersonKeys(kind.signKey, kind.sealKey, kind.pqSignKey)
        else -> null
    }

    /**
     * The fields of the `deviceAdd` of [device] the device keeps, held or beside a header,
     * as its bytes carry it; null where it keeps none. Read from the statements as a load in this
     * store decoded them; where the store took a snapshot instead, its row is read and decoded.
     */
    fun deviceFieldsOf(device: Id): DeviceAddFields? = objectOf(device)?.fields?.kind as? DeviceAddFields

    fun sessionKeyOf(device: Id): PublicBytes? = deviceFieldsOf(device)?.sessionKey

    /**
     * [deviceFieldsOf] of each of [devices], in their order: a store that took a snapshot reads
     * their `deviceAdd`s in one read ([readObjects]), not one by one.
     */
    fun deviceFieldsOfEach(devices: List<Id>): List<DeviceAddFields?> {
        readObjects(devices)
        return devices.map { deviceFieldsOf(it) }
    }

    /** The keys [person]'s signatures are checked under: of the `genesis` or `personAdd` that made them, if held. */
    private fun personPublicKey(person: Id): PersonPublicKey? = when (val kind = objectOf(person)?.fields?.kind) {
        is GenesisFields -> kind.publicKey
        is PersonAddFields -> kind.publicKey
        else -> null
    }

    /** The statement [id] as the codec reads it from its stored bytes; null where there are none. */
    private fun objectOf(id: Id): StatementObject? = objects[id] ?: statementQueries
        .getByStatementId(accountId, id.toByteArray())
        .executeAsOneOrNull()
        ?.let { objectOf(id, it.bytes) }

    /**
     * Reads from their bytes those of [ids] this store has not: where they are more than a few,
     * in one read of their rows ([FEW_POINT_READS]); else each when it is asked for ([objectOf]).
     */
    private fun readObjects(
        ids: Collection<Id>,
        few: Int = FEW_POINT_READS,
    ) {
        val rest = ids.filter { it !in objects }
        if (rest.size <= few) return
        rest.chunked(IDS_IN_ONE_QUERY).forEach { chunk ->
            statementQueries.getStoredBytesOf(accountId, chunk.map { it.toByteArray() })
                .executeAsList()
                .forEach { row -> objectOf(Id.of(row.statementId), row.bytes) }
        }
    }

    /**
     * The statements held that may name a name record or carry a person's `signKey`:
     * `genesis`, `personAdd` and `rename` (`give.TakeRecords`).
     */
    private fun recordIds(): List<Id> = statements().statements.values
        .filter { it is Genesis || it is PersonAdd || it is Rename }
        .map { it.id }

    /**
     * [objectOf] of the record statement [id]. A store that took a snapshot reads the first few
     * from their rows one by one; asked for one more, it reads every record statement it lacks in
     * one read ([readObjects]), once, so that the names of many persons cost no read and decode each.
     */
    private fun recordObjectOf(id: Id): StatementObject? {
        if (id !in objects && !recordsRead) {
            if (recordPointReads < FEW_POINT_READS) {
                recordPointReads += 1
            } else {
                recordsRead = true
                readObjects(recordIds(), few = 0)
            }
        }
        return objectOf(id)
    }

    private fun objectOf(
        id: Id,
        bytes: ByteArray?,
    ): StatementObject? = objects[id] ?: bytes
        ?.let { (statementCodec.read(it) as? Read.Ok)?.value }
        ?.also { objects[id] = it }

    private fun loadStatements(): StatementsHeld {
        val statements = mutableMapOf<Id, Statement>()
        val beside = mutableMapOf<Id, Statement>()
        val void = mutableSetOf<Id>()
        // Consume blobs in the cursor mapper so the list only retains Unit values.
        statementQueries.getByAccountId(accountId) { owner, id, kind, state, signer, device, time, bytes ->
            place(NativeStatement(owner, id, kind, state, signer, device, time, bytes), statements, beside, void)
        }.executeAsList()
        return StatementsHeld(
            account = account,
            person = person,
            device = device,
            statements = statements,
            keptBeside = beside,
            foundVoid = void,
        )
    }

    /** Puts the stored statement [row] where [loadStatements] reads it: held, kept beside a header, or void. */
    private fun place(
        row: NativeStatement,
        statements: MutableMap<Id, Statement>,
        beside: MutableMap<Id, Statement>,
        void: MutableSet<Id>,
    ) {
        val id = Id.of(row.statementId)
        when (row.state) {
            NativeStatementState.HELD -> statements[id] = typed(id, row)

            NativeStatementState.BESIDE -> {
                beside[id] = typed(id, row)
                void += id
            }

            NativeStatementState.VOID -> void += id
        }
    }

    /**
     * The statements as [loadStatements] reads them once the rows of [written] were written in
     * this transaction, where [before] is what a read gave just before those writes and no
     * other row changed since: each of those rows read again by its id and placed as it places
     * it, every other as [before] holds it. A new value with maps of its own: [before] may be
     * shared, and its maps are not changed.
     */
    private fun carried(
        before: StatementsHeld,
        written: Collection<Id>,
    ): StatementsHeld {
        val statements = LinkedHashMap(before.statements)
        val beside = LinkedHashMap(before.keptBeside)
        val void = LinkedHashSet(before.foundVoid)
        written.forEach { id ->
            statements.remove(id)
            beside.remove(id)
            void.remove(id)
            statementQueries.getByStatementId(accountId, id.toByteArray()).executeAsOneOrNull()
                ?.let { row -> place(row, statements, beside, void) }
        }
        return before.copy(statements = statements, keptBeside = beside, foundVoid = void)
    }

    /**
     * The bytes to store for the statement [id], whose row comes to be in the state [now]: none
     * for a void one. Its object is read first in either case, before its row is written: a loss
     * fixed later in the same transaction reads the bytes of each statement it holds that this
     * write drops ([readStatementBytes]), also where the statements held were not read from
     * their bytes in this transaction.
     */
    private fun bytesToWrite(
        id: Id,
        now: String,
    ): ByteArray? {
        val read = objectOf(id)
        return if (now == NativeStatementState.VOID) null else read?.toByteArray()
    }

    /** The typed value of a stored statement, with the signatures recorded beside it. */
    private fun typed(
        id: Id,
        row: NativeStatement,
    ): Statement {
        val read = objects[id] ?: checkNotNull(row.bytes?.let { (statementCodec.read(it) as? Read.Ok)?.value }) {
            "A statement the device keeps has no bytes."
        }
        return read.toStatement(
            StatementSignatures(person = row.personSigned == 1L, device = row.deviceSigned == 1L),
        )
    }

    private fun statementHoldings(statements: StatementsHeld) = Holdings(
        account = statements.account,
        person = statements.person,
        device = statements.device,
        statements = statements.statements,
        keptBeside = statements.keptBeside,
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = statements.foundVoid,
    )

    // ---------------------------------------------------------------- entries

    /**
     * Stores the header [header], received at [receivedAt], with its [payload] if one came, as an
     * entry of its chain or, where [byId], by its id alone. Its `what` is opened under the key of
     * its `gen` and stored in the clear, its signature is checked where its device's `deviceAdd`
     * is held, and the ids it names in `replaces` are indexed. A payload is stored only where it
     * is the header's; one that is and does not read is stored as unreadable, which every rule
     * takes as not there. It judges nothing: the caller takes the header by the rules first, and
     * runs a pass after.
     *
     * @return the typed header, or null where the device cannot read it.
     * @throws IllegalArgumentException where the bytes are not a header of this account, or
     * its `what` does not open, or the payload is not its payload.
     */
    fun storeEntry(
        header: ByteArray,
        payload: ByteArray?,
        receivedAt: Instant,
        byId: Boolean = false,
        /** The device it came from, which no row is written for; null for this device's own. */
        from: Id? = null,
        /**
         * Its signature, checked here by default; or as a caller checked it already
         * ([arrivedHeader] with no `beside`), by the statements the store holds now.
         */
        checkSignature: (HeaderObject) -> Boolean? = { checkEntry(it) },
    ): EntryHeader? {
        val read = requireNotNull((entryCodec.read(header) as? Read.Ok)?.value) {
            "The bytes are not an entry's header."
        }
        require(read.fields.place.acct == account.host) { "The entry is of another account." }
        return withOpener { opener ->
            val keys = opener.keysFor(read)
            val what = keys?.let {
                requireNotNull((entryCodec.openWhat(read, it) as? Read.Ok)?.value) { "The entry's what does not open." }
            }
            val signed = checkSignature(read)
            val typed = what?.let { read.toEntryHeader(it, signed = signed == true) }
            insertEntry(read, what, typed, signed, receivedAt)
            // A header held by its id alone comes with an entry that names it, or when asked for.
            if (!byId) toLeave(NativeOutboxKind.ENTRY, read.id, from, receivedAt)
            val opened = what?.let { keys.to(it) }
            if (payload != null && opened != null && !byId) {
                val match = entryCodec.openPayload(read, opened.second, opened.first, payload)
                require(match != PayloadMatch.NotThisPayload) { "The payload is not the entry's." }
                // One this build cannot read waits with its giver: not held.
                if (match == PayloadMatch.Waits) {
                    payloadsWaited += read.id
                    return typed
                }
                val state = if (match is PayloadMatch.Unreadable) {
                    NativePayloadState.UNREADABLE
                } else {
                    NativePayloadState.HELD
                }
                payloadQueries.insert(accountId, read.id.toByteArray(), payload, state, receivedAt.toColumn())
                if (match is PayloadMatch.Payload && typed != null) indexBlobs(typed, match.fields.blobs)
            }
            typed
        }
    }

    @Suppress("LongParameterList") // What one row of nativeEntry is made of.
    private fun insertEntry(
        read: HeaderObject,
        what: WhatFields?,
        typed: EntryHeader?,
        signed: Boolean?,
        receivedAt: Instant,
    ) {
        val place = read.fields.place
        if (read.format > checkNotNull(token.format)) database.requireNativeReader(accountId, read.toByteArray())
        entryQueries.insert(
            accountId = accountId,
            entryId = read.id.toByteArray(),
            bytes = read.toByteArray(),
            dev = place.dev.toByteArray(),
            auth = place.auth.toByteArray(),
            prev = place.prev?.toByteArray(),
            gen = place.gen.toByteArray(),
            what = what?.let {
                val stored = StoredWhat(it.set, it.deleted, it.replaces.map(Id::toString))
                json.encodeToString(StoredWhat.serializer(), stored)
            },
            item = what?.item?.toByteArray(),
            time = what?.time?.toLong(),
            collection = typed?.let(statements()::itemOf)?.collection?.toByteArray(),
            signed = signed.toCheck(),
            receivedAt = receivedAt.toColumn(),
            payloadHash = payloadHashOf(read),
        )
        what?.replaces?.forEach { named ->
            database.nativeEntryNamesQueries.insert(accountId, named.toByteArray(), read.id.toByteArray())
        }
    }

    /** Records every listing, even when this device does not fetch the file automatically. */
    private fun indexBlobs(
        header: EntryHeader,
        blobs: List<BlobRef>,
    ) {
        val item = statements().itemOf(header)
        // The payload opened, with a key of its collection: the collection is known.
        val collection = checkNotNull(item.collection) { "A payload opened with no collection." }.toByteArray()
        blobs.forEach { blob ->
            database.nativeBlobItemQueries.insert(
                accountId = accountId,
                blobId = blob.id.toByteArray(),
                collection = collection,
                item = item.item.toByteArray(),
            )
            // The size is another device's: checked before it is taken as a number.
            if (nativeBlobSizeFits(blob.size) && keepsAutomatically(blob.size.toLong())) {
                database.nativeBlobQueries.insertOrIgnore(
                    accountId = accountId,
                    blobId = blob.id.toByteArray(),
                    size = blob.size.toLong(),
                    state = NativeBlobState.WANTED,
                    keptBy = NativeBlobKeptBy.RULE,
                )
            }
        }
    }

    internal fun keepsAutomatically(size: Long): Boolean = nativeBlobKeptByRule(size, token.attachmentDownloads)

    /**
     * Reconsider existing listings when this device changes its rule. Never evict an
     * existing replica. A demoted request may still have a reader or a partial file,
     * so let the ordinary demand cache sweep remove it once it is idle.
     */
    internal fun refreshBlobDownloads() {
        val blobs = database.nativeBlobQueries
        if (token.attachmentDownloads == NativeAttachmentDownloads.OnDemand) {
            blobs.demoteAutomaticRequests(accountId)
            return
        }
        withEntryKeys {
            database.nativeBlobItemQueries.getBlobIds(accountId).executeAsList().forEach(::refreshBlobDownload)
        }
    }

    private fun refreshBlobDownload(bytes: ByteArray) {
        val blobs = database.nativeBlobQueries
        val row = blobs.getByBlobId(accountId, bytes).executeAsOneOrNull()
        // Missing originals still belong to this device. The queue checks their size at read time.
        if (row?.keptBy == NativeBlobKeptBy.PINNED) return
        if (row?.state == NativeBlobState.HELD) {
            if (row.keptBy == NativeBlobKeptBy.DEMAND && keepsAutomatically(row.size)) {
                blobs.updateSizeAndKeptBy(row.size, NativeBlobKeptBy.RULE, accountId, bytes)
            }
            return
        }
        fun eligible(size: ULong) = nativeBlobSizeFits(size) && keepsAutomatically(size.toLong())
        val size = readBlobSizes(Id.of(bytes), automatic = true, until = ::eligible).firstOrNull(::eligible)?.toLong()
        when {
            size != null && row == null ->
                blobs.insert(accountId, bytes, size, NativeBlobState.WANTED, NativeBlobKeptBy.RULE)

            size != null -> blobs.updateSizeAndKeptBy(size, NativeBlobKeptBy.RULE, accountId, bytes)

            row?.keptBy == NativeBlobKeptBy.RULE ->
                blobs.updateSizeAndKeptBy(row.size, NativeBlobKeptBy.DEMAND, accountId, bytes)
        }
    }

    /** The items whose stored payloads list [blob]. */
    fun blobItems(blob: Id): Set<ItemKey> = database.nativeBlobItemQueries
        .getByBlobId(accountId, blob.toByteArray())
        .executeAsList()
        .mapTo(mutableSetOf()) { row -> ItemKey(Id.of(row.collection), Id.of(row.item)) }

    /**
     * The signature of [read] checked under its device's key: of the `deviceAdd` of its `dev`
     * the device holds, or else of [beside] where that is the one; null where neither is there.
     * Each header is checked once in a store ([entryChecks]).
     */
    private fun checkEntry(
        read: HeaderObject,
        beside: StatementObject? = null,
    ): Boolean? {
        val statements = statements()
        val dev = read.fields.place.dev
        val add = if (dev in statements.statements || dev in statements.keptBeside) {
            objectOf(dev)
        } else {
            beside?.takeIf { it.id == dev }
        }
        val signKey = (add?.fields?.kind as? DeviceAddFields)?.signKey ?: return null
        return entryChecks.getOrPut(read.id) { signatures.checkEntry(read, signKey) }
    }

    /** The typed value of a stored header, with its facts; null for one the device cannot read. */
    private fun heldHeader(row: NativeEntry): HeldHeader? {
        val what = row.what ?: return null
        val item = row.item ?: return null
        val time = row.time ?: return null
        val auth = Id.of(row.auth)
        val header = EntryHeader(
            id = Id.of(row.entryId),
            device = Id.of(row.dev),
            auth = auth,
            prev = row.prev?.let(Id::of),
            key = entryKey(auth, row.gen),
            signed = row.signed == 1L,
            change = decodedChange(Id.of(item), time, what),
        )
        return HeldHeader(header, storedFacts(row.readable, row.whole, row.verdict))
    }

    internal fun decodedChange(
        item: Id,
        time: Long,
        what: String,
    ): Change {
        val stored = json.decodeFromString(StoredWhat.serializer(), what)
        return Change(
            item = item,
            time = time.toULong(),
            set = stored.set.mapTo(mutableSetOf(), ::FieldPath),
            deleted = stored.del.mapTo(mutableSetOf(), ::FieldPath),
            replaces = stored.replaces.mapTo(mutableSetOf(), Id::parseHex),
        )
    }

    internal fun entryKey(
        auth: Id,
        generation: ByteArray,
    ): KeyRef {
        val gen = Id.of(generation)
        return if (gen == privatePartKeyId(auth)) KeyRef.OfPrivatePart(auth) else KeyRef.OfCollection(gen)
    }

    internal fun storedFacts(
        readable: Long?,
        whole: Long?,
        verdict: String?,
    ): HeaderFacts? = readable?.let {
        HeaderFacts(
            readable = it == 1L,
            whole = whole == 1L,
            verdict = verdict?.let(EntryVerdict::valueOf),
        )
    }

    private fun privatePartKeyId(auth: Id): Id = privatePartKeyIds.getOrPut(auth) { keyCodec.privatePartKeyId(auth) }

    // ---------------------------------------------------------------- what a device records

    /** The last entry this device wrote of [chain]; null for a chain of another device. */
    fun lastWritten(chain: ChainId): Id? = chain
        .takeIf { it.device == device }
        ?.let { database.nativeChainTipQueries.getByAuth(accountId, it.auth.toByteArray()).executeAsOneOrNull() }
        ?.let(Id::of)

    /** Records [entry] as the last this device wrote of [chain], which its next change names as `prev`. */
    fun recordWritten(
        chain: ChainId,
        entry: Id,
    ) {
        require(chain.device == device) { "A device records only its own chains." }
        database.nativeChainTipQueries.upsert(
            entryId = entry.toByteArray(),
            accountId = accountId,
            auth = chain.auth.toByteArray(),
        )
    }

    /** Writes the [facts] of the headers judged by an incremental pass. */
    fun writeFacts(facts: Map<Id, HeaderFacts>) {
        if (facts.size > 1) {
            // Keep the prepared point update for single edits. Limit both the scratch
            // space and the number of SQLite parameters for a large pass.
            for (batch in facts.entries.asSequence().chunked(IDS_IN_ONE_QUERY)) {
                checkActive()
                val groups = batch.groupBy({ it.value }, { it.key.toByteArray() })
                for ((fact, ids) in groups) {
                    entryQueries.updateBatchFacts(
                        readable = fact.readable.toFlag(),
                        whole = fact.whole.toFlag(),
                        verdict = fact.verdict?.name,
                        accountId = accountId,
                        entryIds = ids,
                    )
                }
            }
            return
        }
        facts.forEach { (id, fact) ->
            entryQueries.updateFacts(
                readable = fact.readable.toFlag(),
                whole = fact.whole.toFlag(),
                verdict = fact.verdict?.name,
                accountId = accountId,
                entryId = id.toByteArray(),
            )
        }
    }

    /** Rebuild also restores the item index, including null placements, for every decoded header. */
    fun writeRebuiltFacts(
        holdings: Holdings,
        facts: Map<Id, HeaderFacts>,
    ) {
        holdings.headers.forEach { (id, header) ->
            val fact = facts.getValue(id)
            entryQueries.updateRebuiltFacts(
                readable = fact.readable.toFlag(),
                whole = fact.whole.toFlag(),
                verdict = fact.verdict?.name,
                collection = holdings.collectionOf(header)?.toByteArray(),
                accountId = accountId,
                entryId = id.toByteArray(),
            )
        }
    }

    /**
     * Writes what erasing counts from, for each row
     * of the erasure table on its own: a row that the [items] list for a held payload and
     * that held already keeps its onset, also through a rebuild; one that starts holds since
     * [now]; one that stops is dropped. The payload is due since the earliest onset among the
     * rows that hold. One listed with no row has neither "due since" nor a last day it was
     * found due.
     */
    fun writeErasing(
        items: Collection<ItemAnswer>,
        now: Instant,
    ) {
        items.forEach { answer ->
            answer.payloads.forEach { (entry, rows) ->
                val id = entry.toByteArray()
                if (rows.isEmpty()) {
                    payloadQueries.markNotDue(accountId, id)
                } else {
                    val stored = payloadQueries.getDueRows(accountId, id).executeAsOneOrNull()
                    if (stored != null) writeDue(id, rows, stored.dueRows, now)
                }
            }
        }
    }

    /** The batch already read these timers in the same transaction, before any write to this item. */
    internal fun writeRebuiltErasing(
        answer: ItemAnswer,
        previous: Map<Id, GetRebuildItem>,
        now: Instant,
        resets: RebuildTimerResets,
    ) {
        answer.payloads.forEach { (id, reasons) ->
            val row = previous.getValue(id)
            if (reasons.isNotEmpty()) {
                writeDue(row.entryId, reasons, row.dueRows, now)
            } else if (row.hasRebuildTimer()) {
                resets.add(checkNotNull(row.payloadPosition))
            }
        }
    }

    internal fun writeDue(
        id: ByteArray,
        reasons: Set<ErasingRow>,
        stored: String?,
        now: Instant,
    ) {
        val before = stored?.let { json.decodeFromString(DUE_ROWS, it) }.orEmpty()
        val after = reasons.sortedBy { it.name }.associate { row ->
            row.name to (before[row.name] ?: now.toColumn())
        }
        if (after == before) return
        payloadQueries.markDue(
            dueSince = after.values.min(),
            dueRows = json.encodeToString(DUE_ROWS, after),
            accountId = accountId,
            entryId = id,
        )
    }

    // ---------------------------------------------------------------- the views of items

    /**
     * Records the way back from the person's view of [item] to the item, and the folder
     * [folderId] the view's value files it in, whether or not that folder shows (a view
     * names its item only by a hash).
     */
    fun recordView(
        view: Id,
        item: ItemKey,
        folderId: String?,
        rebuilding: Boolean = false,
    ) {
        val collection = checkNotNull(item.collection) { "A view is of an item of a collection." }.toByteArray()
        val viewId = view.toByteArray()
        val itemId = item.item.toByteArray()
        val views = database.nativeViewQueries
        if (rebuilding && views.hasMapping(accountId, viewId, collection, itemId, folderId).executeAsOne()) return
        views.upsert(
            collection = collection,
            item = itemId,
            folderId = folderId,
            accountId = accountId,
            viewId = viewId,
        )
    }

    /** The item the view [view] is of, if an item with that view has had its rows written. */
    fun itemOfView(view: Id): ItemKey? = database.nativeViewQueries
        .getByViewId(accountId, view.toByteArray())
        .executeAsOneOrNull()
        ?.let { row -> ItemKey(Id.of(row.collection), Id.of(row.item)) }

    /** The items whose view files them in the folder [folderId], whether or not it shows. */
    fun itemsInFolder(folderId: String): List<ItemKey> = database.nativeViewQueries
        .getByFolderId(accountId, folderId)
        .executeAsList()
        .map { row -> ItemKey(Id.of(row.collection), Id.of(row.item)) }

    // ---------------------------------------------------------------- the clock

    /** Visit due payloads whose clock can change. Finish the scan before changing any of them. */
    internal fun forEachDue(
        today: UtcDay,
        visit: (Id, Instant, UtcDay?) -> Unit,
    ) {
        var first = Long.MIN_VALUE
        while (true) {
            val page = payloadQueries.getDuePage(accountId, today.number, first, DUE_PAGE_SIZE).executeAsList()
            for (row in page) {
                visit(
                    Id.of(row.entryId),
                    Instant.fromEpochMilliseconds(checkNotNull(row.dueSince)),
                    row.lastFoundDue?.let(::UtcDay),
                )
            }
            if (page.size < DUE_PAGE_SIZE || page.last().position == Long.MAX_VALUE) return
            first = page.last().position + 1
        }
    }

    /** Only after erasing, before judging the affected items again. */
    internal fun recordFoundDue(day: UtcDay) {
        payloadQueries.recordFoundDue(day = day.number, accountId = accountId)
    }

    /**
     * Erases the payload of [entry]: its bytes go, and its row stays,
     * marked erased at [now]. The caller runs a pass with it in the same transaction. It raises
     * the state's number: a hand-over made before, that may hold the bytes, is not given.
     */
    fun erasePayload(
        entry: Id,
        now: Instant,
        /** A kept copy holds it (`keep.erasedBytes`): erased for the collection as read, its bytes stay. */
        keepBytes: Boolean = false,
    ) {
        if (keepBytes) {
            payloadQueries.eraseKeepingBytes(now = now.toColumn(), accountId = accountId, entryId = entry.toByteArray())
        } else {
            payloadQueries.erase(now = now.toColumn(), accountId = accountId, entryId = entry.toByteArray())
        }
        database.nativeAccountStateQueries.raiseStateNumber(accountId)
    }

    // ---------------------------------------------------------------- kept copies

    /** The ids of the rows of this device's kept copies, worked out under its own secret. */
    fun keptIds(): NativeKeptIds = NativeKeptIds.of(primitives, token)

    /**
     * `true` where the device has stopped: it holds its own `deviceRemove`
     * or `deviceCut`, or its person was removed, so it is no active device by the statements it
     * holds, [statements] by default. A token that names no device is not enrolled, which is
     * another answer.
     */
    fun isStopped(statements: StatementsHeld = statements()): Boolean =
        device != null && !stateOf(statements).isActive(device)

    /**
     * `true` where this build is below the account's minimum version by the statements it holds,
     * [statements] by default: it neither writes nor serves, and shows what it holds read-only.
     */
    fun minimumVersion(): ULong = stateOf(statements()).minimumVersion

    fun isBelowMinimum(statements: StatementsHeld = statements()): Boolean = stateOf(statements).belowMinimum

    /** The account's state by [statements]: the [giverState]'s where they are the statements held now. */
    private fun stateOf(statements: StatementsHeld): AccountState = if (statements === held) {
        giverState().state
    } else {
        AccountState.of(statementHoldings(statements))
    }

    /**
     * The bytes of the statement [id] as the device read it, for a kept copy fixed in this
     * transaction: also of one a later statement of the same arrival dropped, whose row keeps
     * no bytes any more.
     */
    internal fun readStatementBytes(id: Id): ByteArray? = objectOf(id)?.toByteArray()

    /**
     * [readStatementBytes] of each of [ids], handed to [use] a group of [IDS_IN_ONE_QUERY] at a
     * time, each id with its bytes in the order of [ids], so that no more than one group's bytes
     * are held at once: those read from their bytes in this store as it read them, before any row
     * of this transaction lost its bytes; the rest from their rows. Where more than a few are not
     * read in this store, the rest of each group is read at once by id, as stored
     * (`getCopiedBytesOf`); else each by itself. A store that took a snapshot read none from its
     * bytes. An id with no bytes comes with null.
     */
    internal fun readStatementBytes(
        ids: List<Id>,
        use: (List<Pair<Id, ByteArray?>>) -> Unit,
    ) {
        val one = ids.count { it !in objects } <= FEW_POINT_READS
        ids.chunked(IDS_IN_ONE_QUERY).forEach { group ->
            val rest = group.filter { it !in objects }
            val stored = if (one || rest.isEmpty()) {
                emptyMap()
            } else {
                statementQueries.getCopiedBytesOf(accountId, rest.map { it.toByteArray() }).executeAsList()
                    .associate { Id.of(it.statementId) to it.copiedBytes }
            }
            use(
                group.map { id ->
                    val bytes = objects[id]?.toByteArray() ?: if (one) readStatementBytes(id) else stored[id]
                    id to bytes
                },
            )
        }
    }

    /**
     * The statement [bytes] as a kept copy holds it: with the checks of its signatures recorded
     * when the copy was fixed. Null where the bytes do not read.
     */
    internal fun keptStatement(
        bytes: ByteArray,
        personSigned: Boolean,
        deviceSigned: Boolean,
    ): Statement? = (statementCodec.read(bytes) as? Read.Ok)?.value
        ?.toStatement(StatementSignatures(person = personSigned, device = deviceSigned))

    /**
     * The header of [row] as a kept copy holds it: its signature as checked when the copy was
     * fixed, [signed]; null where the device cannot read it.
     */
    internal fun keptHeader(
        row: NativeEntry,
        signed: Boolean,
    ): EntryHeader? = heldHeader(row)?.header?.copy(signed = signed)

    /**
     * The values of the payload of [entry], a header of [collection] a kept copy holds, opened
     * under its key whatever its state for the collection as the device reads it: a payload a
     * copy holds keeps its bytes. Null where there are no bytes, or they
     * are not readable.
     */
    fun keptPayloadValues(
        entry: Id,
        collection: Id,
    ): List<PayloadValue>? = openedPayload(entry, kept = collection)?.values

    /**
     * Removes what discarding the kept copies of a collection freed (`keep.discard`): each header,
     * with its payload, what it names and what is still to be left of it; each payload of a header
     * that stays, erased with its bytes; and the row of each blob, whose file the sweep deletes.
     * It raises the state's number: a hand-over made before may hold them.
     */
    fun forget(
        freed: CollectionParts,
        now: Instant,
    ) {
        (freed.payloads - freed.headers).forEach { entry ->
            val id = entry.toByteArray()
            payloadQueries.erase(now = now.toColumn(), accountId = accountId, entryId = id)
            payloadQueries.dropErasedBytes(accountId = accountId, entryId = id)
        }
        freed.headers.chunked(IDS_IN_ONE_QUERY).forEach { chunk ->
            val ids = chunk.map(Id::toByteArray)
            ids.forEach { id ->
                payloadQueries.deleteByEntryId(accountId = accountId, entryId = id)
                entryQueries.deleteByEntryId(accountId = accountId, entryId = id)
            }
            // Neither table has an index by these ids: each delete reads the account's rows once.
            database.nativeEntryNamesQueries.deleteByNamers(accountId = accountId, entryIds = ids)
            database.nativeOutboxQueries.deleteObjects(
                accountId = accountId,
                kind = NativeOutboxKind.ENTRY,
                objectIds = ids,
            )
        }
        freed.blobs.forEach { blob ->
            database.nativeBlobQueries.deleteByBlobId(accountId, blob.toByteArray())
            database.nativeBlobItemQueries.deleteByBlobId(accountId, blob.toByteArray())
        }
        // No statement changes: what was read of them stays as it is.
        database.nativeAccountStateQueries.raiseStateNumber(accountId)
    }

    /** The blobs the held payload of [entry] lists whose files the device holds (`keep.fixCopy`'s `blobsOf`). */
    fun heldBlobsOf(entry: Id): Set<Id> = payloadBlobs(entry).orEmpty()
        .map { it.id }
        .filterTo(mutableSetOf()) { blob ->
            database.nativeBlobQueries.getByBlobId(accountId, blob.toByteArray()).executeAsOneOrNull()
                ?.state == NativeBlobState.HELD
        }

    // ---------------------------------------------------------------- other objects

    /** Stores the name record [bytes]; the id it is stored by is its own. */
    fun storeNameRecord(bytes: ByteArray): Id {
        val read = requireNotNull((nameCodec.read(bytes) as? Read.Ok)?.value) { "The bytes are not a name record." }
        database.nativeNameQueries.insert(accountId, read.id.toByteArray(), bytes)
        return read.id
    }

    /** `true` where the device holds the name record [id]. */
    fun holdsNameRecord(id: Id): Boolean =
        database.nativeNameQueries.getByNameId(accountId, id.toByteArray()).executeAsOneOrNull() != null

    /**
     * The id of [person]'s name record now: the one the latest `rename` of them names, by its
     * `n`, else the one of the `genesis` or `personAdd` that made them. Null where the device
     * holds no such statement.
     */
    fun currentNameId(person: Id): Id? = nameOwner(person)?.let { owner ->
        when (val kind = recordObjectOf(owner)?.fields?.kind) {
            is RenameFields -> kind.name
            is GenesisFields -> kind.name
            is PersonAddFields -> kind.name
            else -> null
        }
    }

    internal fun nameFormat(person: Id): ULong? = nameOwner(person)?.let { recordObjectOf(it)?.format }

    internal fun renamedPerson(rename: Rename): Id? = (objectOf(rename.id)?.fields?.kind as? RenameFields)?.person

    private fun nameOwner(person: Id): Id? {
        val renames = statements().statements.values.filterIsInstance<Rename>()
        readObjects(renames.map { it.id })
        val renamed = renames
            .filter { renamedPerson(it) == person }
            .maxWithOrNull(compareBy<Rename> { it.base.n }.thenBy { it.id })
        return renamed?.id ?: person
    }

    /** The bytes of [person]'s name record now ([currentNameId]), where the device holds it. */
    fun nameRecordBytes(person: Id): ByteArray? = currentNameId(person)?.let { id ->
        database.nativeNameQueries.getByNameId(accountId, id.toByteArray()).executeAsOneOrNull()?.bytes
    }

    /** The bytes of [person]'s recovery box, where the device keeps one. */
    fun recoveryBoxBytes(person: Id): ByteArray? =
        database.nativeBoxQueries.getByPerson(accountId, person.toByteArray()).executeAsOneOrNull()

    /** `true` where the device keeps a recovery box of [person]. */
    fun keepsRecoveryBox(person: Id): Boolean = recoveryBoxBytes(person) != null

    /**
     * Keeps [bytes] as [person]'s recovery box, as `give.TakeRecords.boxes` said: it
     * judges nothing.
     */
    fun keepRecoveryBox(
        person: Id,
        bytes: ByteArray,
    ) {
        database.requireNativeReader(accountId, bytes)
        database.nativeBoxQueries.insert(accountId, person.toByteArray(), bytes)
    }

    /**
     * The statements held that may name a name record or carry a person's `signKey`, as the
     * codec read them: `genesis`, `personAdd` and `rename` (`give.TakeRecords`). A store that
     * took a snapshot reads those in one read ([readObjects]).
     */
    fun recordStatements(): List<StatementObject> {
        val ids = recordIds()
        readObjects(ids)
        return ids.mapNotNull(::objectOf)
    }

    /** The name in the name record [id], if the device holds it and it reads. */
    fun name(id: Id): String? = database.nativeNameQueries
        .getByNameId(accountId, id.toByteArray())
        .executeAsOneOrNull()
        ?.let { (nameCodec.read(it.bytes) as? Read.Ok)?.value?.fields?.name }

    /**
     * The name record that the statement which made [person] names, if the device holds both:
     * the `name` of their `genesis` or `personAdd`.
     */
    fun personName(person: Id): String? = currentNameId(person)?.let(::name)

    /**
     * Stores the recovery box [bytes] if it is the first of its person that checks: its
     * signature under the key of the statement that made its person.
     *
     * @return `true` if the box checks.
     */
    fun storeRecoveryBox(bytes: ByteArray): Boolean {
        val box = (kit.readBox(bytes) as? Read.Ok)?.value ?: return false
        if (box.fields.acct != account.host) return false
        val keys = personPublicKey(box.fields.person) ?: return false
        if (!signatures.checkRecoveryBox(box, keys)) return false
        database.requireNativeReader(accountId, bytes)
        database.nativeBoxQueries.insert(accountId, box.fields.person.toByteArray(), bytes)
        return true
    }

    /** Stores the [secret] of the key [keyId] of [collection], as its keybox held it. */
    fun storeKey(
        collection: Id,
        keyId: Id,
        secret: ByteArray,
    ) {
        database.nativeKeyQueries.insert(accountId, collection.toByteArray(), keyId.toByteArray(), secret)
    }

    /** Every collection key whose secret the device stores, by collection and id. */
    fun storedKeys(): Set<CollectionKey> = database.nativeKeyQueries
        .getByAccountId(accountId)
        .executeAsList()
        .mapTo(mutableSetOf()) { CollectionKey(Id.of(it.collection), Id.of(it.keyId)) }

    /** The stored secret of the key [keyId] of [collection]; null where there is none. The caller wipes it. */
    fun keySecret(
        collection: Id,
        keyId: Id,
    ): ByteArray? = database.nativeKeyQueries
        .getSecret(accountId, collection.toByteArray(), keyId.toByteArray())
        .executeAsOneOrNull()

    /** `true` if the device stores the secret of the key [keyId] of [collection]. */
    fun holdsKey(
        collection: Id,
        keyId: Id,
    ): Boolean = database.nativeKeyQueries
        .hasKey(accountId, collection.toByteArray(), keyId.toByteArray())
        .executeAsOne()

    // ---------------------------------------------------------------- keys for whoever opens

    /**
     * The working keys of [key], a header's `gen`, in [collection]: a collection's from its
     * stored secret, the private part's derived from the sealing secret, never stored. Null
     * where the device holds no such key. The caller wipes them.
     */
    fun workingKeys(
        key: KeyRef,
        collection: Id?,
    ): WorkingKeys? = when (key) {
        is KeyRef.OfPrivatePart -> if (key.person == person && collection == person) {
            val sealing = sealingSecret()
            try {
                keyCodec.privatePartKeys(sealing, account.host, person)
            } finally {
                sealing.fill(0)
            }
        } else {
            null
        }

        is KeyRef.OfCollection -> collection?.let { id ->
            val secret = database.nativeKeyQueries
                .getSecret(accountId, id.toByteArray(), key.key.toByteArray())
                .executeAsOneOrNull()
                ?: return null
            try {
                keyCodec.workingKeys(secret, id, key.key)
            } finally {
                secret.fill(0)
            }
        }
    }

    /**
     * The secret [change] is sealed under, for the writer (`EntryWriter.finish`): the
     * collection's key, or the sealing secret for the private part. Null where the device
     * holds no such key. The caller wipes it.
     */
    fun writeKey(change: PlannedChange): WriteKey? = when (val key = change.key) {
        is KeyRef.OfPrivatePart -> WriteKey.OfPrivatePart(sealingSecret())

        is KeyRef.OfCollection ->
            database.nativeKeyQueries
                .getSecret(accountId, change.collection.toByteArray(), key.key.toByteArray())
                .executeAsOneOrNull()
                ?.let(WriteKey::OfCollection)
    }

    /**
     * The values of the payload of [entry], opened under its key: null where the device does
     * not hold it, or it is not readable. The values may be secrets.
     */
    fun payloadValues(entry: Id): List<PayloadValue>? = openedPayload(entry)?.values

    /** Only the current item's held payloads are eligible, and only when requested by the row writer. */
    internal fun payloadValues(
        entry: Id,
        row: GetRebuildItem?,
    ): List<PayloadValue>? {
        val header = row?.inlineHeader ?: return payloadValues(entry)
        val payload = row.inlinePayload ?: return payloadValues(entry)
        return openStoredPayload(GetHeaderForPayload(header, row.item, row.time, row.what), payload, null)?.values
    }

    /**
     * The blobs the payload of [entry] lists, with their sizes as stored;
     * null where the device does not hold it, or it is not readable.
     */
    fun payloadBlobs(entry: Id): List<BlobRef>? = openedPayload(entry)?.blobs

    /**
     * The sizes as stored that the payloads the device holds list for [blob], each once, as
     * they list them: none where no held payload lists it. Each is another device's word,
     * and may be no size a blob can have. For an [automatic] fetch in a shared account,
     * a listing without a payer must not hide another size that has one. Stop at
     * the first [until] match if the caller already knows which size it wants.
     */
    fun listedBlobSizes(
        blob: Id,
        automatic: Boolean = false,
        until: (ULong) -> Boolean = { false },
    ): List<ULong> = blobSizes(blob, blobItems(blob), until, automatic)

    /**
     * Of [listedBlobSizes], those that a held payload of a collection the device reads now lists:
     * it is an active device, and its person has access to the collection, or it is the person's
     * own private part. A loss leaves the payloads of a collection held, in its kept copy, after
     * the device stopped reading it.
     */
    fun readBlobSizes(
        blob: Id,
        automatic: Boolean = false,
        until: (ULong) -> Boolean = { false },
    ): List<ULong> {
        val giver = giverState()
        if (!giver.state.isActive(device)) return emptyList()
        val read = blobItems(blob)
            .filter { mayRead(it.collection, giver.holdings, giver.state, giver.keys) }
        return blobSizes(blob, read, until, automatic)
    }

    /** Preserve listing order. Inspect each held payload once, including competing sizes. */
    private fun blobSizes(
        blob: Id,
        items: Collection<ItemKey>,
        until: (ULong) -> Boolean,
        automatic: Boolean,
    ): List<ULong> {
        val giver = if (automatic && account.type.countsIntake) giverState() else null
        fun eligible(entry: HeldHeader) = giver == null || giver.blobWriter(entry) != null
        val sizes = linkedSetOf<ULong>()
        for (item in items) {
            visitHeldPayloads(heldEntries(item).filter(::eligible), { it.header.id }) { _, payload ->
                for (ref in payload.blobs) {
                    if (ref.id == blob && sizes.add(ref.size) && until(ref.size)) return sizes.toList()
                }
            }
        }
        return sizes.toList()
    }

    /**
     * The values at [path] of the payloads of the item [item] that the device holds and that
     * list [blob] with its size as stored: an element that came from another device keeps
     * naming its blob, whether or not its file is here. The values may
     * hold a file key.
     */
    fun heldValuesListing(
        item: ItemKey,
        blob: BlobRef,
        path: String,
    ): List<String> {
        if (item !in blobItems(blob.id)) return emptyList()
        return item(item).mapNotNull { held ->
            if (payload(held.header.id) != PayloadState.Held) return@mapNotNull null
            val fields = openedPayload(held.header.id)?.takeIf { blob in it.blobs } ?: return@mapNotNull null
            fields.values.firstOrNull { it.path == path }?.value
        }
    }

    /**
     * One item's held entries, in caller order. Bound the sealed bytes in each batch.
     * The point reader checks held state too, including for large or missing values.
     */
    internal fun forEachHeldPayload(
        ids: List<Id>,
        consume: (Id, PayloadFields) -> Unit,
    ) {
        visitHeldPayloads(ids.asSequence(), { it }, consume)
    }

    // An entry id commits to one payload. Remember only ids from successful opens
    // within a session's statement snapshot. Never cache a payer or a permission.
    private class BlobListings {
        val empty = mutableSetOf<Id>()
        var last: Pair<Id, Id>? = null
    }

    private var listings: BlobListings? = null

    private fun heldEntries(item: ItemKey): Sequence<HeldHeader> = itemRows(item).asSequence()
        .filter { it.state == NativePayloadState.HELD }
        .filterNot { listings?.empty?.contains(Id.of(it.entryId)) == true }
        .map { decode(item, it) }

    private inline fun <T> visitHeldPayloads(
        entries: Sequence<T>,
        idOf: (T) -> Id,
        consume: (T, PayloadFields) -> Unit,
    ) {
        withOpener { opener ->
            for (batch in entries.chunked(PAYLOAD_BATCH)) {
                checkActive()
                val small = smallHeldPayloads(batch.map(idOf))
                for (entry in batch) {
                    val id = idOf(entry)
                    val fields = opener.openHeld(id, small[id]) ?: continue
                    consume(entry, fields)
                }
            }
        }
    }

    /** One bounded batch of sealed rows. Missing or larger entries use the ordinary point reads. */
    internal fun smallHeldPayloads(ids: List<Id>): Map<Id, GetSmallHeldPayloads> = entryQueries
        .getSmallHeldPayloads(accountId, ids.map { it.toByteArray() }, SMALL_PAYLOAD_BYTES)
        .executeAsList()
        .associateBy { Id.of(it.entryId) }

    /** Bound this optional read by both count and bytes. A miss uses keptPayloadValues. */
    internal fun smallKeptValues(
        collection: Id,
        winners: Set<Id>,
    ): Map<Id, List<PayloadValue>> {
        if (winners.size !in 2..PAYLOAD_BATCH) return emptyMap()
        val rows = database.nativeCopyQueries.getSmallCopyPayloads(
            accountId,
            winners.map { it.toByteArray() },
            SMALL_PAYLOAD_BYTES,
        ).executeAsList()
        return EntryOpener(collection).use { opener ->
            rows.associate { row ->
                val header = GetHeaderForPayload(row.bytes, row.item, row.time, row.what)
                val values = row.payload?.let { opener.open(header, it)?.values }
                Id.of(row.entryId) to values.orEmpty()
            }
        }
    }

    /**
     * The payload of [entry], opened: one that is held; or, for a kept copy of the collection
     * [kept], one whose bytes stay for it, held or erased for the collection as read.
     */
    private fun openedPayload(
        entry: Id,
        kept: Id? = null,
    ): PayloadFields? {
        val row = entryQueries.getPayloadForOpening(accountId, entry.toByteArray()).executeAsOneOrNull() ?: return null
        if (row.state != NativePayloadState.HELD && !(kept != null && row.state == NativePayloadState.ERASED)) {
            return null
        }
        val payload = row.payload ?: return null
        return openStoredPayload(GetHeaderForPayload(row.bytes, row.item, row.time, row.what), payload, kept)
    }

    private fun openStoredPayload(
        header: GetHeaderForPayload,
        payload: ByteArray,
        kept: Id?,
    ): PayloadFields? = withOpener(kept) { it.open(header, payload) }

    private var arrivalOpener: EntryOpener? = null

    /** Reuse working keys during one synchronous pass under the vault lock. End it before judging new statements. */
    internal fun <T> withEntryKeys(block: () -> T): T {
        check(arrivalOpener == null)
        return EntryOpener(null).use { opener ->
            arrivalOpener = opener
            try {
                block()
            } finally {
                arrivalOpener = null
            }
        }
    }

    /** Kept copies use their own collection and never borrow live working keys. */
    private inline fun <T> withOpener(
        kept: Id? = null,
        block: (EntryOpener) -> T,
    ): T {
        val active = arrivalOpener
        if (active != null && kept == null) return block(active)
        return EntryOpener(kept).use(block)
    }

    private inner class EntryOpener(private val kept: Id?) : AutoCloseable {
        private var collection: Id? = null
        private var generation: KeyRef? = null
        private var keys: WorkingKeys? = null

        fun keysFor(read: HeaderObject): WorkingKeys? {
            val current = kept ?: statementHoldings().collectionOfAuth(read.fields.place.auth)
            if (keys == null || current != collection || read.key != generation) {
                close()
                keys = workingKeys(read.key, current)
                collection = current
                generation = read.key
            }
            return keys
        }

        fun openHeld(
            id: Id,
            row: GetSmallHeldPayloads?,
        ): PayloadFields? {
            if (row == null) return openedPayload(id)
            val header = GetHeaderForPayload(row.bytes, row.item, row.time, row.what)
            return row.payload?.let { open(header, it) }
        }

        fun open(
            header: GetHeaderForPayload,
            payload: ByteArray,
        ): PayloadFields? {
            val what = header.storedWhat() ?: return null
            val read = (entryCodec.read(header.bytes) as? Read.Ok)?.value ?: return null
            val current = keysFor(read) ?: return null
            return (entryCodec.openPayload(read, what, current, payload) as? PayloadMatch.Payload)?.fields
        }

        override fun close() {
            keys?.wipe()
            keys = null
        }
    }

    /** The person's sealing secret, a copy the caller wipes. */
    private fun sealingSecret(): ByteArray = Base64.decode(token.sealingSecret)

    // ---------------------------------------------------------------- what giving asks

    internal fun syncState() = database.nativeAccountStateQueries.getSyncState(accountId).executeAsOne()

    internal fun headerCount(): Long = syncState().headers

    override fun chains(): List<ChainId> = entryQueries
        .getChains(accountId)
        .executeAsList()
        .map { ChainId(Id.of(it.dev), Id.of(it.auth)) }

    override fun countingEnds(chain: ChainId): List<Id> = entryQueries
        .getCountingEnds(accountId, chain.device.toByteArray(), chain.auth.toByteArray())
        .executeAsList()
        .map(Id::of)

    override fun wholeEnds(chain: ChainId): List<HeldHeader>? {
        val ids = entryQueries
            .getWholeEnds(accountId, chain.device.toByteArray(), chain.auth.toByteArray(), MAX_CUT_ENDS + 1L)
            .executeAsList()
        // On a wide fork, one sequential read beats a separate walk back from every end.
        if (ids.size > MAX_CUT_ENDS) return null
        return ids.map { header(Id.of(it)) ?: return null }
    }

    /** By the chain's index, as [header] answers each header: one it reads, with its `what`, `item` and `time`. */
    override fun links(chain: ChainId): Map<Id, Id?> = entryQueries
        .getLinks(accountId, chain.device.toByteArray(), chain.auth.toByteArray())
        .executeAsList()
        .associate { Id.of(it.entryId) to it.prev?.let(Id::of) }

    override fun anyHeaderOf(device: Id): HeldHeader? = entryQueries
        .getAnyByDev(accountId, device.toByteArray())
        .executeAsOneOrNull()
        ?.let(::heldHeader)

    override fun lacking(): Map<ItemKey, Set<Id>> = database.nativeAskQueries
        .getByKind(accountId, NativeAskKind.HEADER)
        .executeAsList()
        .groupBy({ ItemKey(it.collection?.let(Id::of), Id.of(it.item)) }, { Id.of(it.entryId) })
        .mapValues { (_, ids) -> ids.toSet() }

    override fun notReceived(): List<Id> = database.nativeAskQueries
        .getEntriesByKind(accountId, NativeAskKind.PAYLOAD)
        .executeAsList()
        .map(Id::of)
        .distinct()

    /**
     * One currently held listing the peer may see. A hint from the caller is not proof.
     * Recheck placement, permission and held state even on successive pieces.
     */
    internal fun firstListing(
        blob: Id,
        preferred: Id?,
        accepts: (EntryHeader) -> Boolean,
    ): Id? {
        val items = blobItems(blob)
        fun lists(entry: Id): Boolean {
            if (payloadBlobs(entry).orEmpty().none { it.id == blob }) return false
            listings?.last = blob to entry
            return true
        }

        val previous = preferred?.let {
            entryQueries.getWithHeldPayload(accountId, it.toByteArray()).executeAsOneOrNull()
                ?.let(::heldHeader)?.header
        }
        if (previous != null && statements().itemOf(previous) in items && accepts(previous)) {
            if (listings?.last == (blob to previous.id) || lists(previous.id)) return previous.id
        }
        return items.asSequence()
            .flatMap { item(it).asSequence() }
            .map { it.header }
            .firstOrNull { accepts(it) && lists(it.id) }?.id
    }

    // Intake needs all matching writers, even if the first listing already matches the size.
    override fun listing(
        blob: Id,
        size: ULong?,
    ): List<HeldHeader> = buildList {
        for (item in blobItems(blob)) {
            visitHeldPayloads(heldEntries(item), { it.header.id }) { held, payload ->
                val empty = listings?.empty
                if (empty != null && empty.size < EMPTY_LISTING_LIMIT && payload.blobs.isEmpty()) {
                    empty += held.header.id
                }
                if (payload.blobs.any { it.id == blob && (size == null || it.size == size) }) add(held)
            }
        }
    }

    /**
     * The module's question (`give.GiveQuestions.namedInPrivatePart`) by index: for each chain
     * of this person's private part, one by each of the person's devices, the headers that name
     * one of its headers, by the chain's index and the names' key; then the module's own test
     * of each naming header (read, and not of a private part) and its item.
     */
    override fun namedInPrivatePart(): Map<ItemKey, Set<Id>> {
        val statements = statements()
        val holdings = statementHoldings()
        val part = holdings.privatePartOf(person) ?: return emptyMap()
        val devices = (statements.statements.values + statements.keptBeside.values)
            .filter { it is DeviceAdd && it.by == person }
            .map { it.id }
            .distinct()
        val out = LinkedHashMap<ItemKey, MutableSet<Id>>()
        devices.forEach { dev ->
            val rows = entryQueries.getNamingChain(accountId, dev.toByteArray(), part.toByteArray()).executeAsList()
            rows.forEach { row ->
                val naming = heldHeader(row.toEntry()) ?: return@forEach
                val counts = naming.facts?.readable == true && holdings.privatePartOfHeader(naming.header) == null
                if (!counts) return@forEach
                out.getOrPut(statements.itemOf(naming.header)) { LinkedHashSet() } += Id.of(row.named)
            }
        }
        return out
    }

    /**
     * The held headers whose `hash` names [bytes] as their payload: by the
     * index on the hash, each checked by the module (`codec.Entries.namesPayload`). Whether
     * the payload opens is the store's when it stores it.
     */
    fun headersOfPayload(bytes: ByteArray): List<Id> {
        val hash = entryCodec.payloadHash(bytes)
        return entryQueries.getByPayloadHash(accountId, hash).executeAsList().mapNotNull { row ->
            val read = (entryCodec.read(row.bytes) as? Read.Ok)?.value ?: return@mapNotNull null
            read.id.takeIf { entryCodec.namesPayload(read, bytes) }
        }
    }

    /** The `hash` of the payload [read] names; empty where it names none. */
    private fun payloadHashOf(read: HeaderObject): ByteArray = read.fields.payloadHash?.toByteArray() ?: ByteArray(0)

    /**
     * Writes what each item of [items] asks its peers for, as its answer says (`lacking` and
     * the fields shown as not received); [all] for a rebuild, which answers every item, so
     * that an item it no longer lists asks for nothing.
     */
    fun writeAsks(
        items: Map<ItemKey, ItemAnswer>,
        all: Boolean,
    ) {
        val queries = database.nativeAskQueries
        if (all) {
            queries.deleteByAccountId(accountId)
        } else if (items.size == 1) {
            val key = items.keys.single()
            queries.deleteByItem(accountId, key.collection?.toByteArray(), key.item.toByteArray())
        } else {
            for (batch in items.keys.asSequence().chunked(IDS_IN_ONE_QUERY)) {
                checkActive()
                val groups = batch.groupBy({ it.collection }, { it.item.toByteArray() })
                for ((collection, ids) in groups) {
                    queries.deleteByItems(accountId, collection?.toByteArray(), ids)
                }
            }
        }
        items.forEach { (key, answer) -> appendAsks(key, answer) }
    }

    /** A full rebuild cleared all asks once, before answering its first item. */
    internal fun appendAsks(
        key: ItemKey,
        answer: ItemAnswer,
    ) {
        val queries = database.nativeAskQueries
        val collection = key.collection?.toByteArray()
        answer.lacking.forEach { id ->
            queries.insert(accountId, collection, key.item.toByteArray(), NativeAskKind.HEADER, id.toByteArray())
        }
        answer.fields.values
            .mapNotNull { (it.shown as? Shown.NotReceived)?.entry }
            .distinct()
            .forEach { id ->
                queries.insert(
                    accountId,
                    collection,
                    key.item.toByteArray(),
                    NativeAskKind.PAYLOAD,
                    id.toByteArray(),
                )
            }
    }

    // ---------------------------------------------------------------- the bytes handed on

    /** The bytes of the statement [id] as received; null where it holds only its id, or nothing. */
    fun statementBytes(id: Id): ByteArray? = statementQueries
        .getBytes(accountId, id.toByteArray())
        .executeAsOneOrNull()
        ?.bytes

    /** The size of [statementBytes] of the statement [id], read without its bytes; null where there are none. */
    fun statementSize(id: Id): Int? = statementQueries
        .getSize(accountId, id.toByteArray())
        .executeAsOneOrNull()
        ?.size
        ?.toInt()

    /** The bytes of the header [id] as received. */
    fun headerBytes(id: Id): ByteArray? = entryQueries.getBytes(accountId, id.toByteArray()).executeAsOneOrNull()

    /** The bytes of the payload of [entry] as received, where it is held and reads. */
    fun payloadBytes(entry: Id): ByteArray? = payloadQueries
        .getByEntryId(accountId, entry.toByteArray())
        .executeAsOneOrNull()
        ?.takeIf { it.state == NativePayloadState.HELD }
        ?.bytes

    /**
     * The bytes of every statement the device keeps, `genesis` first and then each person's by
     * `n`: what a pairing hands a new device. They are read in one go for
     * each [PAIRING_QUERY_SIZE] of them (`getStoredBytesOf`); a row of the `void` state has none.
     */
    fun keptStatementBytes(): List<ByteArray> = buildList { forEachKeptStatement { add(it) } }

    /** Pass each ordered group directly to the caller, without holding the whole history. */
    internal fun forEachKeptStatement(consume: (ByteArray) -> Unit) {
        val ids = statements().statements.values
            .sortedWith(compareBy<Statement> { it.id != account.host }.thenBy { it.by }.thenBy { it.base.n })
            .map { it.id }
        ids.chunked(PAIRING_QUERY_SIZE).forEach { group ->
            val stored = statementQueries.getStoredBytesOf(accountId, group.map { it.toByteArray() })
                .executeAsList()
                .associate { Id.of(it.statementId) to it.bytes }
            group.forEach { id -> consume(checkNotNull(stored[id]) { "A statement the device keeps has no bytes." }) }
        }
    }

    // ---------------------------------------------------------------- what arrives

    /**
     * The statement [read], as the rules read it: its signatures checked where the key is
     * there, among the statements held and those of [batch] (a `personAdd` that comes with the
     * statements it made). Null where it is of another account or carries a key that is not
     * usable: refused. One the device keeps, held or beside a header, with every check recorded
     * as passed, is not checked again ([recordedChecks]).
     */
    fun typedStatement(
        read: StatementObject,
        batch: Collection<StatementObject>,
    ): Pair<Statement, StatementSignatures?>? {
        val ofAccount = read.fields.common.acct?.let { it == account.host } ?: (read.id == account.host)
        if (!ofAccount) return null
        recordedChecks(read.id)?.let { recorded -> return read.toStatement(recorded) to recorded }
        if (!signatures.hasUsableKeys(read)) return null
        batch.forEach { other -> if (other.id !in objects) objects[other.id] = other }
        val checked = checkStatement(read)
        return read.toStatement(checked) to checked
    }

    /**
     * The checks recorded of the statement [id] where the device keeps it, held or beside a
     * header, and each passed: its id is the hash of its bytes, so the same bytes check the same
     * under the same key. Null for any other, one whose checks are not recorded among them:
     * [typed] reads a check not made as failed, so neither is taken from here.
     */
    private fun recordedChecks(id: Id): StatementSignatures? {
        val kept = statements().let { it.statements[id] ?: it.keptBeside[id] } ?: return null
        if (kept.id != id || !kept.personSigned) return null
        if (kept is DeviceAdd && !kept.deviceSigned) return null
        return StatementSignatures(person = true, device = kept is DeviceAdd)
    }

    /**
     * Writes what `give.takeStatements` gave: each statement now held,
     * kept beside a header or found void, and each it dropped, from the rows as they are; the
     * statements in [reads] are those offered, with their recorded checks. Raises the state's
     * number where anything changed, and stores the keys a keybox of a statement taken holds
     * for this device's person, and those a statement taken declares that a keybox held before
     * holds ([storeKeysOfTaken]).
     *
     * @return `true` where a row changed.
     */
    @Suppress("LongParameterList") // What was taken, its reads, when, and for whom rows are written.
    fun recordTaken(
        taken: StatementsTaken,
        reads: Map<Id, Pair<StatementObject, StatementSignatures?>>,
        receivedAt: Instant,
        /** When each statement that waited first came: it is stored with that time, not [receivedAt]. */
        came: Map<Id, Instant> = emptyMap(),
        /** The device each statement came from, which no row is written for; null for this device's own. */
        from: (Id) -> Id? = { null },
    ): Boolean {
        // The statements `give.takeStatements` judged against: [taken] was made of them.
        val before = statements()
        val after = taken.statements
        val ids = listOf(before, after)
            .flatMapTo(mutableSetOf()) { it.statements.keys + it.keptBeside.keys + it.foundVoid }
            .filter { id -> stateOf(after, id).let { it != null && it != stateOf(before, id) } }
        ids.forEach { id -> reads[id]?.first?.let { objects[id] = it } }
        // What this write drops, read from the rows before any is written: at once where many, as
        // a `personRemove` that makes many statements void drops them (a store that took a snapshot).
        readObjects(ids)
        val written = mutableListOf<Id>()
        val gained = mutableListOf<Id>()
        ids.forEach { id ->
            val now = checkNotNull(stateOf(after, id))
            val was = stateOf(before, id)
            written += id
            if (isGained(was, now)) gained += id
            val read = reads[id]
            val bytes = bytesToWrite(id, now)
            if (was == null) {
                val (statementObject, checked) = checkNotNull(read) {
                    "A statement the device was not offered changed."
                }
                val statement = statementObject.toStatement(checked)
                insertStatement(statement, checked, bytes, now, came[id] ?: receivedAt)
            } else {
                statementQueries.updateState(
                    state = now,
                    bytes = bytes,
                    accountId = accountId,
                    statementId = id.toByteArray(),
                )
            }
        }
        val changed = written.isNotEmpty()
        if (changed) {
            database.nativeAccountStateQueries.raiseStateNumber(accountId)
            held = carried(before, written)
            storeKeysOfTaken(taken.taken)
        }
        gained.forEach { toLeave(NativeOutboxKind.STATEMENT, it, from(it), receivedAt) }
        recordPersons(gained.mapNotNull { after.statements[it] ?: after.keptBeside[it] })
        // Each loss is fixed here, in order, in the transaction that took the statements and
        // before any entry or payload of the arrival is taken.
        if (taken.losses.isNotEmpty()) NativeKeptCopies(database, this).fix(taken.losses, receivedAt)
        return changed
    }

    private fun stateOf(
        statements: StatementsHeld,
        id: Id,
    ): String? = when (id) {
        in statements.statements -> NativeStatementState.HELD
        in statements.keptBeside -> NativeStatementState.BESIDE
        in statements.foundVoid -> NativeStatementState.VOID
        else -> null
    }

    /**
     * Keeps the void `deviceAdd` [read] beside a header of its device that the device now
     * holds, and raises the state's number.
     */
    fun keepBeside(
        read: StatementObject,
        receivedAt: Instant,
        /** The device it came from, which no row is written for; null for this device's own. */
        from: Id? = null,
    ) {
        objects[read.id] = read
        val row = statementQueries.getByStatementId(accountId, read.id.toByteArray()).executeAsOneOrNull()
        if (row?.state == NativeStatementState.BESIDE) return
        val gained = isGained(row?.state, NativeStatementState.BESIDE)
        if (row == null) {
            val checked = checkStatement(read)
            val statement = read.toStatement(checked)
            insertStatement(statement, checked, read.toByteArray(), NativeStatementState.BESIDE, receivedAt)
        } else {
            statementQueries.updateState(
                state = NativeStatementState.BESIDE,
                bytes = read.toByteArray(),
                accountId = accountId,
                statementId = read.id.toByteArray(),
            )
        }
        database.nativeAccountStateQueries.raiseStateNumber(accountId)
        held = held?.let { carried(it, listOf(read.id)) }
        if (gained) {
            toLeave(NativeOutboxKind.STATEMENT, read.id, from, receivedAt)
            recordPersons(listOf(read.toStatement(null)))
        }
    }

    // ---------------------------------------------------------------- what is left in the mailbox

    /**
     * A statement the device did not hold, [was] void or not there, that it holds [now]: kept,
     * or kept beside a header.
     */
    private fun isGained(
        was: String?,
        now: String,
    ): Boolean = (was == null || was == NativeStatementState.VOID) && now != NativeStatementState.VOID

    /**
     * The one place a row of what is still to be left is
     * written: for the object [id] of [kind] the device holds from now on, inside the
     * transaction that stores it. Every way of storing a statement or an entry of the chain
     * passes here: a save, an arrival from a session or the mailbox, what woke in the inbox, the
     * host's statements, a pairing; of what a pairing installs, only the device's own `deviceAdd`
     * ([recordTaken]'s `leaves`). A row for each device the module says to leave things for
     * (`give.mailboxReceivers`), but [from], the device it came from, and the device a
     * `deviceAdd` adds, whose id is the statement's. To a device that is not active, only a
     * removal the module would hand it (`give.GiverState.notActiveReceiversOf`, by
     * `give.mayHandNotActive`), and never an entry: only for such a statement are the devices
     * that are not active worked out. The module checks an active receiver when it makes the
     * item. It reads no chain: the statements, held already, and the account's
     * `nativePeer` rows where a person has more than one active device beside this one.
     */
    private fun toLeave(
        kind: String,
        id: Id,
        from: Id?,
        at: Instant,
    ) {
        val active = outboxReceivers(at) ?: return
        val notActive = if (kind == NativeOutboxKind.STATEMENT) {
            val giverState = giverState()
            giverState.holdings.statement(id)
                ?.let(giverState::notActiveReceiversOf)
                .orEmpty()
        } else {
            emptyList()
        }
        (active + notActive).forEach { receiver ->
            if (receiver != from && receiver != id) outbox.add(receiver, kind, id, at.toColumn())
        }
    }

    /**
     * The active devices [toLeave] writes rows for (`leaveActiveReceivers`), by the statements
     * held now and when each device was met, at [at]; null where this device stopped, or keeps
     * its relay storage off: then no row is written, for any device. Kept while the statements
     * stay the same. It works out none of the devices that are not active.
     */
    private fun outboxReceivers(at: Instant): List<Id>? {
        // With relay storage off nothing is left there: no row is written.
        if (!token.relayStorage) return null
        val giverState = giverState()
        leaveTo?.takeIf { it.first === giverState }?.let { return it.second }
        val to = leaveActiveReceivers(database, this, at.toEpochMilliseconds())
        leaveTo = giverState to to
        return to
    }

    /**
     * Records the person of each `deviceAdd` of [gained], the statements the device came to hold
     * ([isGained]), but its own (`sync.NativePeers.recordPerson`, `nativePeer.person`): kept also
     * once the `deviceAdd` is dropped. Where every way of storing a statement passes, as [toLeave]
     * is: an arrival from a session or the mailbox, what woke in the inbox, the host's statements,
     * a pairing. One query for each 500 such `deviceAdd` statements, a pairing's whole history
     * among them; none for any other statement, and none for a device held before.
     */
    private fun recordPersons(gained: List<Statement>) {
        val adds = gained.filter { it is DeviceAdd && it.id != device }
        if (adds.isEmpty()) return
        peers.recordPersons(adds.associate { it.id to it.by })
    }

    /**
     * Opens the keybox of the statement [id] for this device's person that the rules read
     * (`StatementObject.keyboxOf`) with the person's sealing keys, and stores each
     * key the rules read of it whose secret checks against its commitment,
     * for each collection a statement held declares it for. Only a statement the device keeps,
     * by the host and with its signature recorded as checked, gives keys: the box read is the
     * first for the person, in a `create` the host's first for the key it declares, and that key
     * alone. A later box for the person is never opened, also where the first does not open.
     */
    fun storeKeysOf(id: Id) {
        storeKeysOf(id, Declarations(listOf(id)))
    }

    /**
     * [storeKeysOf] with the declarations [declared] already found, so that one call that opens
     * several boxes finds them once ([Declarations]); each `(collection, key)` stored.
     */
    private fun storeKeysOf(
        id: Id,
        declared: Declarations,
    ): Set<CollectionKey> {
        val box = keyboxOf(id) ?: return emptySet()
        declared.readFor(box.keys)
        return openKeybox(box, declared)
    }

    /**
     * The keybox of the statement [id] the rules read for this device's person: the first for the
     * person, in a statement the device keeps, by the host, with its signature recorded as checked.
     */
    private fun keyboxOf(id: Id): ReadKeybox? = objectOf(id)?.keyboxOf(person, recordedChecks(id))

    /**
     * Opens [box] and stores each key of it whose secret checks against its commitment, for each
     * collection a statement held declares it for ([storeKeysOf]); each `(collection, key)` stored.
     */
    private fun openKeybox(
        box: ReadKeybox,
        declared: Declarations,
    ): Set<CollectionKey> {
        val secret = sealingSecret()
        val sealing = try {
            SealingKeys.of(primitives, secret)
        } finally {
            secret.fill(0)
        }
        val stored = mutableSetOf<CollectionKey>()
        // Every secret handed on is wiped on every way out, also where a store throws.
        var keys = emptyList<KeySecret>()
        try {
            keys = try {
                keyCodec.openKeybox(account.host, box.fields, sealing) { key ->
                    declared[key]?.first()?.commit?.takeIf { key in box.keys }
                }
            } finally {
                sealing.wipe()
            }
            keys.forEach { key ->
                declared[key.id].orEmpty()
                    .mapTo(LinkedHashSet()) { it.collection }
                    .forEach {
                        storeKey(it, key.id, key.secret)
                        stored += CollectionKey(it, key.id)
                    }
            }
        } finally {
            for (index in keys.indices) keys[index].secret.fill(0)
        }
        return stored
    }

    /**
     * Each key's declarations in the statements [first] and those held, [first]'s first and in
     * that order, found when the key is first asked for. One id has one commitment, which it
     * hashes; the `create`s that share a first record declare it for each of their collections.
     * One pass finds the statements that may declare each key ([declaring]). A statement is read
     * from its bytes only where its typed value cannot tell ([typedDeclarations]), or where it
     * may declare a key asked for: a store that took a snapshot holds the statements typed, not
     * read from their bytes. Those that may declare a key of one box it reads at once ([readFor]).
     */
    private inner class Declarations(
        private val first: List<Id>,
        private val source: ((Id) -> StatementObject)? = null,
    ) {
        private fun original(id: Id) = source?.invoke(id) ?: objectOf(id)

        // Like KeyState, count a declaration only once its collection's create is held.
        private val created by lazy(LazyThreadSafetyMode.NONE) { giverState().state.created }

        /** For each key, the statements that may declare it, in the order above. */
        private val declaring: Map<Id, List<Id>> by lazy(LazyThreadSafetyMode.NONE) {
            val order = (first + statements().statements.keys).distinct()
            val typed = order.map(::typedDeclarations)
            if (source == null) readObjects(order.filterIndexed { at, _ -> typed[at] == null })
            val out = HashMap<Id, MutableList<Id>>()
            order.forEachIndexed { at, id ->
                val keys = typed[at] ?: original(id)?.declaredKeys?.map { it.id }.orEmpty()
                keys.distinct().forEach { out.getOrPut(it) { ArrayList() } += id }
            }
            out
        }
        private val byKey = HashMap<Id, List<DeclaredKey>>()

        /**
         * Each statement's declarations by key, in their order within each key: grouped once, so
         * that a `rekey` of many keys whose box holds them all is not scanned once for each key.
         */
        private val byStatement = HashMap<Id, Map<Id, List<DeclaredKey>>>()

        /**
         * Reads at once the statements that may declare one of [keys] not asked for yet
         * ([readObjects]), so that a box of many keys, or many boxes asked for together, cost no
         * read of a statement for each.
         */
        fun readFor(keys: Collection<Id>) {
            if (source != null) return
            readObjects(keys.filter { it !in byKey }.flatMap { declaring[it].orEmpty() }.distinct())
        }

        operator fun get(key: Id): List<DeclaredKey>? = byKey.getOrPut(key) {
            declaring[key].orEmpty().flatMap { declarationsOf(it)[key].orEmpty() }
        }.takeIf { it.isNotEmpty() }

        private fun declarationsOf(id: Id): Map<Id, List<DeclaredKey>> = byStatement.getOrPut(id) {
            original(id)?.declaredKeys?.filter { it.collection in created }?.groupBy { it.id }.orEmpty()
        }

        /** Keys newly declared or made eligible by [taken] that an earlier box could supply. */
        fun missingKeys(taken: List<Statement>): MutableSet<CollectionKey> {
            val declarations = taken.filterIsInstance<CarriesKeys>().flatMap { it.keys.declarations }
            val newCollections = taken.filterIsInstance<Create>().mapTo(HashSet()) { it.id }
            if (declarations.isEmpty() && newCollections.isEmpty()) return mutableSetOf()
            val stored = storedKeys()
            val missing = declarations
                .map { CollectionKey(it.collection, it.key) }
                .filterTo(HashSet()) { it !in stored && it.collection in created }
            if (newCollections.isNotEmpty()) {
                // A rekey and its box can both arrive before the collection they name.
                giverState().keys.held.filterTo(missing) { it.collection in newCollections && it !in stored }
            }
            return missing
        }
    }

    /**
     * The keys the typed value of the statement [id] the device keeps shows its bytes declare:
     * none for a kind with no keys part, and of one the host signed those of its bytes
     * (`codec.StatementObject.toStatement`). Null for any other, whose typed value declares
     * nothing whatever its bytes do: its bytes are read.
     */
    private fun typedDeclarations(id: Id): List<Id>? {
        val typed = statements().let { it.statements[id] ?: it.keptBeside[id] } ?: return null
        if (typed !is CarriesKeys) return emptyList()
        val byHost = typed.personSigned && typed.by == account.host && typed.id != account.host
        return if (byHost) typed.keys.declarations.map { it.key } else null
    }

    /**
     * Stores the keys of each statement [taken] ([storeKeysOf]), and opens again the box of
     * each statement held before whose box read for this device's person holds a key one of
     * them declares for a collection the device stores no secret of it for. The rules take a
     * statement of the host before those before it, so a `grant` can be held before the
     * `create` or the `rekey` that declares its key: its box gives that key once both are held,
     * whichever came first. A `create` also makes earlier declarations for that collection
     * eligible. A box is reopened only for a `(collection, key)` still missing from storage.
     *
     * The statements that may declare a key of any box of [taken] are read at once, before any
     * box opens; the older statements whose boxes may hold a missing key are read in groups, and
     * each is checked against what is still missing just before its box opens, as one by one.
     */
    private fun storeKeysOfTaken(taken: List<Statement>) {
        val ids = taken.mapTo(LinkedHashSet()) { it.id }
        val declared = Declarations(ids.toList())
        val boxes = taken.mapNotNull { keyboxOf(it.id) }
        declared.readFor(boxes.flatMapTo(LinkedHashSet()) { it.keys })
        boxes.forEach { openKeybox(it, declared) }
        val missing = declared.missingKeys(taken)
        if (missing.isEmpty()) return
        val older = statements().statements.values.filter { it is CarriesKeys && it.id !in ids }
        var at = 0
        while (missing.isNotEmpty() && at < older.size) {
            val group = ArrayList<Statement>()
            while (at < older.size && group.size < IDS_IN_ONE_QUERY) {
                older[at++].takeIf { boxMayHold(it, missing) }?.let(group::add)
            }
            readObjects(group.map { it.id })
            declared.readFor(group.mapNotNull { keyboxOf(it.id) }.flatMapTo(LinkedHashSet()) { it.keys })
            for (statement in group) {
                if (missing.isEmpty()) break
                if (boxMayHold(statement, missing)) missing -= storeKeysOf(statement.id, declared)
            }
        }
    }

    /** `true` where a box of [statement] for this device's person names a key of [missing], by its typed value. */
    private fun boxMayHold(
        statement: Statement,
        missing: Set<CollectionKey>,
    ): Boolean = statement is CarriesKeys &&
        statement.keys.boxes.any { box -> box.person == person && missing.any { it.key in box.keys } }

    /**
     * The header [read] as the rules take it (`give.ArrivedHeader`), with its signature as
     * checked ([checkEntry]): its `what` opened under the key of its `gen`; or, where the device
     * holds no such key, its fields in the clear. Null where it is of another account, told
     * before anything is checked, or where its `what` does not open under a key the device holds:
     * refused. A caller that hands the signature to [storeEntry], with no statement taken
     * between, checks it once.
     *
     * [beside], the `deviceAdd` that came beside it, checks the signature where the device holds
     * no `deviceAdd` of its `dev` and [beside] is that one: for the intake, which decides the two
     * together (`give.Intake`). A signature so checked is not one to store.
     */
    fun arrivedHeader(
        read: HeaderObject,
        beside: StatementObject? = null,
    ): Pair<ArrivedHeader, Boolean?>? {
        val place = read.fields.place
        if (place.acct != account.host) return null
        return withOpener { opener ->
            val keys = opener.keysFor(read)
            if (keys == null) {
                val signed = checkEntry(read, beside)
                val header = ArrivedHeader.Unopened(
                    id = read.id,
                    device = place.dev,
                    auth = place.auth,
                    prev = place.prev,
                    key = read.key,
                    signed = signed == true,
                )
                header to signed
            } else {
                val what = (entryCodec.openWhat(read, keys) as? Read.Ok)?.value ?: return@withOpener null
                val signed = checkEntry(read, beside)
                ArrivedHeader.Opened(read.toEntryHeader(what, signed == true)) to signed
            }
        }
    }

    /**
     * `true` where the sealed `what` of the header [read] is one this build cannot read
     * (`codec.Read.Waits`: a field it does not know that is needed), under a key the device holds:
     * the header waits with its giver, neither stored, nor counted, nor refused. `false` where it
     * opens, does not open, or the device holds no key it opens under.
     */
    fun whatWaits(read: HeaderObject): Boolean {
        val place = read.fields.place
        if (place.acct != account.host) return false
        return withOpener { opener ->
            val keys = opener.keysFor(read) ?: return@withOpener false
            entryCodec.openWhat(read, keys) == Read.Waits
        }
    }

    /**
     * The entries whose payload [storeEntry] or [storePayload] was handed and did not store,
     * since this build cannot read it (`codec.PayloadMatch.Waits`): it waits with its giver.
     */
    private val payloadsWaited = HashSet<Id>()

    /** `true` where a payload of [entry] was handed to this store and waits ([payloadsWaited]). */
    fun payloadWaited(entry: Id): Boolean = entry in payloadsWaited

    /**
     * `true` where [payload] is the payload of the header [read] and this build cannot read it
     * (`codec.PayloadMatch.Waits`: a field it does not know that is needed): it waits with its
     * giver, and is neither stored nor counted. `false` where the device
     * cannot tell: it holds no key the header's `what` opens under.
     */
    fun payloadWaits(
        read: HeaderObject,
        payload: ByteArray,
    ): Boolean {
        val place = read.fields.place
        if (place.acct != account.host) return false
        return withOpener { opener ->
            val keys = opener.keysFor(read) ?: return@withOpener false
            val what = (entryCodec.openWhat(read, keys) as? Read.Ok)?.value ?: return@withOpener false
            entryCodec.openPayload(read, what, keys, payload) == PayloadMatch.Waits
        }
    }

    /** [payloadWaits] for the header [entry] the device holds, by its id; `false` where it holds none. */
    fun payloadWaits(
        entry: Id,
        payload: ByteArray,
    ): Boolean {
        val read = headerBytes(entry)?.let { (entryCodec.read(it) as? Read.Ok)?.value } ?: return false
        return payloadWaits(read, payload)
    }

    /**
     * Stores [bytes] as the payload of the header [entry] the device holds, received at
     * [receivedAt]: a payload that came for a header held before, or one taken again after it
     * was erased. Stored as unreadable where it is the header's and does not
     * read. It judges nothing: the caller took it by the rules, and runs a
     * pass after.
     *
     * @throws IllegalArgumentException where the header is not held or the bytes are not its payload.
     */
    fun storePayload(
        entry: Id,
        bytes: ByteArray,
        receivedAt: Instant,
    ) {
        val row = entryQueries.getHeaderForPayload(accountId, entry.toByteArray()).executeAsOneOrNull()
        val read = requireNotNull(row?.let { (entryCodec.read(it.bytes) as? Read.Ok)?.value }) {
            "The payload's header is not held."
        }
        val what = requireNotNull(row.storedWhat()) { "The payload's header does not read." }
        withOpener { opener ->
            val keys = requireNotNull(opener.keysFor(read)) { "The payload's key is not held." }
            val match = entryCodec.openPayload(read, what, keys, bytes)
            require(match != PayloadMatch.NotThisPayload) { "The payload is not the entry's." }
            // One this build cannot read waits with its giver: not held.
            if (match == PayloadMatch.Waits) {
                payloadsWaited += entry
                return
            }
            val state = if (match is PayloadMatch.Unreadable) NativePayloadState.UNREADABLE else NativePayloadState.HELD
            val existing = payloadQueries.getByEntryId(accountId, entry.toByteArray()).executeAsOneOrNull()
            when (existing?.state) {
                null -> payloadQueries.insert(accountId, entry.toByteArray(), bytes, state, receivedAt.toColumn())

                NativePayloadState.ERASED -> payloadQueries.refetch(
                    bytes = bytes,
                    state = state,
                    receivedAt = receivedAt.toColumn(),
                    accountId = accountId,
                    entryId = entry.toByteArray(),
                )

                else -> return
            }
            val typed = header(entry)?.header
            if (match is PayloadMatch.Payload && typed != null) indexBlobs(typed, match.fields.blobs)
        }
    }

    private fun GetHeaderForPayload.storedWhat(): WhatFields? {
        val stored = what?.let { json.decodeFromString(StoredWhat.serializer(), it) } ?: return null
        return WhatFields(
            item = Id.of(checkNotNull(item)),
            time = checkNotNull(time).toULong(),
            set = stored.set,
            deleted = stored.del,
            replaces = stored.replaces.map(Id::parseHex),
        )
    }

    private companion object {
        const val DUE_PAGE_SIZE = 512L
        const val MAX_CUT_ENDS = 4
        const val EMPTY_LISTING_LIMIT = 1024
        const val PAYLOAD_BATCH = 64
        const val SMALL_PAYLOAD_BYTES = 4096L

        /** Up to this many statements' bytes are read one by one ([readStatementBytes]); more in one read. */
        const val FEW_POINT_READS = 4

        /** The most ids one query names ([readObjects], [forget]), well below SQLite's limit. */
        const val PAIRING_QUERY_SIZE = 16
        const val IDS_IN_ONE_QUERY = 500
        val json = Json

        /** `nativePayload.dueRows`: the name of each row that holds to its onset, in milliseconds. */
        val DUE_ROWS = MapSerializer(String.serializer(), Long.serializer())
    }
}

/** The naming header of a row of `getNamingChain`, as a row of `nativeEntry`. */
private fun GetNamingChain.toEntry() = NativeEntry(
    accountId = accountId,
    entryId = entryId,
    bytes = bytes,
    dev = dev,
    auth = auth,
    prev = prev,
    gen = gen,
    what = what,
    item = item,
    time = time,
    collection = collection,
    signed = signed,
    readable = readable,
    whole = whole,
    verdict = verdict,
    receivedAt = receivedAt,
    payloadHash = payloadHash,
)

/**
 * A person's public keys, as the `genesis` or `personAdd` that made them carries them: [signKey],
 * Ed25519, [sealKey], and [pqSignKey], ML-DSA-65.
 */
data class NativePersonKeys(
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val pqSignKey: PublicBytes,
)
