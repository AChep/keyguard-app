@file:Suppress("ReturnCount") // A statement is not signed from the first reason it cannot be.

package com.artemchep.keyguard.provider.nativeaccount.host

import app.cash.sqldelight.TransactionCallbacks
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.VaultIconRecords
import com.artemchep.keyguard.feature.nativeaccount.give.Basis
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.Granted
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.NewKey
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.REMOVAL_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.SealingSources
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.SignedRemoval
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.isRekeyNeeded
import com.artemchep.keyguard.feature.nativeaccount.write.settings
import com.artemchep.keyguard.feature.nativeaccount.write.vaultIcon
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.nativeAccountToken
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaver
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.store.NativeStatementSnapshots
import com.artemchep.keyguard.provider.nativeaccount.store.within
import com.artemchep.keyguard.provider.nativeaccount.sync.NativePeers
import kotlin.io.encoding.Base64
import kotlin.time.Instant

/** The most `rekey` statements one command signs: the module plans each from the state the one before left. */
private const val REKEY_LIMIT = 1_000

/** Observations of active peers are advisory. Only the host's signed settings change the minimum. */
class NativeUpgradePreview internal constructor(
    internal val basis: Basis,
    val current: ULong,
    val target: ULong,
    val readers: Map<Id, Reader>,
) {
    class Reader(
        val formats: List<ULong>,
        val observedAt: Long?,
    )
}

/** What signing a statement of the host gives. */
sealed interface NativeHostAnswer {
    /**
     * Signed, taken and applied: the rows are rebuilt. [statements] are the ids of what was
     * signed, in order; empty only for a command that found nothing to sign ([NativeHostSigner.rekey]).
     */
    class Signed(val statements: List<Id>) : NativeHostAnswer {
        override fun toString(): String = "Signed(${statements.size})"
    }

    /** The app password does not open the person's signing seed: nothing is signed. */
    data object WrongPassword : NativeHostAnswer

    /** The account is not there, or another build made it. */
    data object NoAccount : NativeHostAnswer

    /**
     * Nothing is signed. The writer can give a [reason]. A command that exceeds the rekey
     * limit rolls back in full and returns a refusal without a reason.
     */
    data class Refused(val reason: StatementRefusal?) : NativeHostAnswer

    /**
     * Nothing is signed: the rows [ids] the user saw were written since, or are gone. They
     * read again and decide again.
     */
    data class Changed(val ids: List<String>) : NativeHostAnswer

    /**
     * Nothing is signed: a removal's plan, made again under the lock, is not the one of the
     * preview the host saw (its mark differs). They read the preview again and decide again.
     */
    data object PlanChanged : NativeHostAnswer

    /**
     * Nothing is signed: a `deviceCut` of the device that signs it, which would stop that device
     * before any other device could hear of the cut. A device leaves an account by the command
     * a person removes a device of their own with ([NativeHostSigner.removeDevice]).
     */
    data object CutsItself : NativeHostAnswer
}

/**
 * A statement this device's person signed, with what the device stores beside it in the
 * transaction that takes it: the secrets of the keys it declares ([newKeys], the writer's to
 * hand back and the caller's to store and wipe), and any name or shared icon record it names.
 */
internal class NativeSigned(
    val statement: FinishedStatement,
    val newKeys: List<NewKey> = emptyList(),
    val nameRecord: ByteArray? = null,
    val pages: List<FinishedStatement> = emptyList(),
    val iconRecord: PublicBytes? = null,
) {
    /** Wipes the secrets of [newKeys]. */
    fun wipe() = newKeys.forEach { it.key.secret.fill(0) }

    override fun toString(): String = "NativeSigned(${statement.statement.id})"
}

/**
 * The statements the host signs with the app password, under the
 * lock: the caller opened the person's signing [seed] outside it, and wipes it. Each reads the
 * account's state again in its transaction, has the protocol module's writer make the statement
 * for the state as it is then, takes it by the module's taking rule, stores the keys and name
 * records it gives this device ([take]), and runs a rebuild, which writes the rows. All of it, or
 * none.
 */
@Suppress("TooManyFunctions", "LargeClass") // One function for each command, and the signing they share.
class NativeHostSigner internal constructor(
    private val crypto: NativeAccountCrypto,
    /** The most `rekey` statements one command signs; a test makes it small. */
    internal val rekeyLimit: Int,
    /** The most bytes of a removal: the module's [REMOVAL_LIMIT]; a test makes it smaller. */
    removalLimit: Int = REMOVAL_LIMIT,
    /** The vault's statement snapshots, which a command's store takes the statements from. */
    private val snapshots: NativeStatementSnapshots? = null,
) {
    constructor(
        crypto: NativeAccountCrypto,
        snapshots: NativeStatementSnapshots? = null,
    ) : this(crypto, REKEY_LIMIT, snapshots = snapshots)

    private val primitives = Primitives(crypto)
    private val writer = StatementWriter(primitives)

    /** No action is available on a build with only the v1 writer. */
    internal fun previewUpgrade(
        database: Database,
        accountId: String,
        target: ULong,
    ): NativeUpgradePreview? {
        val store = storeOf(database, accountId) ?: return null
        val local = store.device ?: return null
        val state = store.giverState().state
        if (store.person != store.account.host || !state.isActiveDeviceOf(local, store.person)) return null
        if (!AccountFormats.Current.canRaise(state.minimumVersion, target)) return null
        val peers = NativePeers(database, accountId)
        val readers = state.devices.filter { (id, device) -> id != local && device.active }.keys.associateWith {
            val known = peers.capabilities(local, it)
            NativeUpgradePreview.Reader(known.formats, known.observedAt)
        }
        return NativeUpgradePreview(Basis.of(store.statements()), state.minimumVersion, target, readers)
    }

    @Suppress("LongParameterList")
    internal fun raiseMinimum(
        database: Database,
        accountId: String,
        preview: NativeUpgradePreview,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit,
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        val held = store.statements()
        if (!preview.basis.isCurrent(held) || store.minimumVersion() != preview.current) {
            throw Answered(NativeHostAnswer.PlanChanged)
        }
        if (!AccountFormats.Current.canRaise(preview.current, preview.target)) {
            throw Answered(NativeHostAnswer.Refused(StatementRefusal.VersionNotImplemented))
        }
        sequenceOf({ writer.settings(held, preview.target, person, genesisOf(store)).signed() })
    }

    private val hosts = HostStatementWriter(primitives, removalLimit = removalLimit)
    private val saver = NativeSaver(primitives)

    /**
     * A `purge` of the items the user saw: one for each collection they are of. Each of
     * [reads] is a `cipher` row and the revision it had when the user saw it; each of
     * [withoutRevision] is a row whose caller holds no revision, for which only "the row is
     * there" is checked. Under the lock, where any of them was written since or is gone,
     * nothing is signed and the answer is [NativeHostAnswer.Changed]. The collection's own item
     * is never deleted for good.
     */
    @Suppress("LongParameterList") // The rows, the person's seed, and the transaction they are signed in.
    fun purge(
        database: Database,
        accountId: String,
        reads: List<NativeRead>,
        seed: ByteArray,
        now: Instant,
        withoutRevision: Collection<String> = emptyList(),
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        require(reads.all { it.kind == NativeRowKind.Cipher }) { "A purge deletes items." }
        val rows = reads.map { it.id to it.revision } + withoutRevision.map { it to null }
        val items = rows.distinctBy { it.first }.map { (cipherId, revision) ->
            val item = ItemIds.item(cipherId)?.takeIf { ItemIds.text(it) == cipherId }
            if (item == ItemIds.CollectionItem) {
                throw Answered(NativeHostAnswer.Refused(StatementRefusal.CollectionItem))
            }
            val row = database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull()
                ?.takeIf { it.accountId == accountId && (revision == null || it.dataRevCounter == revision) }
            val collection = row?.data_?.collectionIds?.singleOrNull()?.let(Id::parseHex)
            Triple(cipherId, collection, item)
        }
        val changed = items.filter { (_, collection, item) -> collection == null || item == null }.map { it.first }
        if (changed.isNotEmpty()) throw Answered(NativeHostAnswer.Changed(changed))
        items
            .groupBy({ checkNotNull(it.second) }, { checkNotNull(it.third) })
            .map { (collection, ids) ->
                { writer.purge(store.statements(), collection, ids, person, genesisOf(store)).signed() }
            }
            .asSequence()
    }

    /**
     * What deleting [collection] for good would take away now ([collectionDeletePreview]), read
     * inside the caller's transaction with no password.
     */
    fun previewDelete(
        database: Database,
        accountId: String,
        collection: Id,
    ): NativeCollectionDeletePreviewAnswer {
        val store = storeOf(database, accountId) ?: return NativeCollectionDeletePreviewAnswer.NoAccount
        if (store.isBelowMinimum()) return NativeCollectionDeletePreviewAnswer.Refused(StatementRefusal.BelowMinimum)
        return when (val planned = collectionDeletePreview(database, store, collection)) {
            is Planned.Refused -> NativeCollectionDeletePreviewAnswer.Refused(planned.reason)
            is Planned.Ready -> NativeCollectionDeletePreviewAnswer.Ready(planned.plan)
        }
    }

    /**
     * A `collectionDelete` of [collection], as the host saw it in the preview of [mark]
     * ([previewDelete]). Under the lock it is read again: where its items, its readers or its
     * name changed since, or it is gone, nothing is signed and the answer is
     * [NativeHostAnswer.PlanChanged]. [after] is as in [remove].
     */
    @Suppress("LongParameterList") // The collection, the mark seen, the person's seed, and the transaction.
    fun deleteCollection(
        database: Database,
        accountId: String,
        collection: Id,
        mark: NativeCollectionDeleteMark,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        val preview = (collectionDeletePreview(database, store, collection) as? Planned.Ready)?.plan
        if (preview?.mark != mark) throw Answered(NativeHostAnswer.PlanChanged)
        sequenceOf({ writer.collectionDelete(store.statements(), collection, person, genesisOf(store)).signed() })
    }

    internal fun sharingOptions(
        database: Database,
        accountId: String,
        subject: NativeSharingSubject,
    ): NativeSharingOptions? = storeOf(database, accountId)?.sharingOptions(database, subject)

    internal fun isCurrent(
        database: Database,
        plan: NativeSharingPlan,
    ): Boolean = storeOf(database, plan.reviewed.accountId)?.let { plan.current(database, it) } == true

    @Suppress("LongParameterList")
    fun createCollection(
        database: Database,
        accountId: String,
        name: String,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer =
        share(database, accountId, name, NativeSharingSubject.NewCollection, emptyMap(), seed, now, after)

    @Suppress("LongParameterList")
    fun grant(
        database: Database,
        accountId: String,
        collection: Id,
        to: Id,
        level: GrantLevel,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer =
        share(database, accountId, null, NativeSharingSubject.Guest(to), mapOf(collection to level), seed, now, after)

    /**
     * Gives access to [subject] at the level each id of [selected], the other side, has there: the
     * [name] of a new collection, its grants and their keyboxes commit together. Only the final
     * rekey loop may end the sequence.
     */
    @Suppress("LongParameterList")
    internal fun share(
        database: Database,
        accountId: String,
        name: String?,
        subject: NativeSharingSubject,
        selected: Map<Id, GrantLevel>,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit,
        plan: NativeSharingPlan? = null,
    ): NativeHostAnswer {
        var created: Id? = null
        return sign(
            database,
            accountId,
            seed,
            now,
            after = after,
            finish = { store, _ ->
                val state = store.giverState().state
                when {
                    !state.grantsApplied(selected, subject, created) -> NativeHostAnswer.Refused(null)

                    name == null -> null

                    else -> {
                        val save =
                            NativeSave(listOf(NativeChange.CollectionName(checkNotNull(created).toString(), name)))
                        val saved = saver.saveIn(database, accountId, save, now)
                        NativeHostAnswer.Refused(null).takeIf { saved !is NativeSaveAnswer.Saved }
                    }
                }
            },
        ) { store, person, sources ->
            if (plan != null && !plan.current(database, store)) throw Answered(NativeHostAnswer.PlanChanged)
            sequence {
                if (name != null) {
                    yield {
                        when (val signed = writer.create(store.statements(), person, genesisOf(store))) {
                            is Signed.Refused -> signed

                            is Signed.Done -> {
                                val value = signed.value
                                val id = value.statement.statement.id
                                created = id
                                Signed.Done(NativeSigned(value.statement, listOf(NewKey(id, value.key))))
                            }
                        }
                    }
                }
                for (target in selected.keys.sorted()) {
                    val collection = subject.collectionOf(target, created)
                    val recipient = subject.personOf(target)
                    val level = selected.getValue(target)
                    yield {
                        hosts.grant(store.statements(), collection, recipient, level, person, sources).signedGrant()
                    }
                }
                if (selected.isNotEmpty()) yieldAll(rekeys(store, person, sources))
            }
        }
    }

    internal fun vaultIcon(
        database: Database,
        accountId: String,
        change: NativeSigningAction.VaultIcon,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        if (store.statements().vaultIcon?.id?.toString() != change.previousRevision) {
            throw Answered(NativeHostAnswer.PlanChanged)
        }
        val codec = VaultIconRecords(primitives)
        val record = change.png?.let { codec.create(Base64.decode(it)) }
        val decision = VaultIconChange(record?.let(codec::id))
        sequenceOf({
            when (val signed = writer.vaultIcon(store.statements(), decision, person, genesisOf(store))) {
                is Signed.Refused -> signed
                is Signed.Done -> Signed.Done(NativeSigned(signed.value, iconRecord = record))
            }
        })
    }

    /** A `rename` of [of], an active person, to [name], with its new name record. */
    @Suppress("LongParameterList") // Whom, the name, the person's seed, and the transaction.
    fun rename(
        database: Database,
        accountId: String,
        of: Id,
        name: String,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
        expectedNameId: Id? = null,
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        if (expectedNameId != null && store.currentNameId(of) != expectedNameId) {
            throw Answered(NativeHostAnswer.PlanChanged)
        }
        sequenceOf({
            when (val signed = hosts.rename(store.statements(), of, name, person, genesisOf(store))) {
                is Signed.Refused -> signed

                is Signed.Done -> Signed.Done(
                    NativeSigned(signed.value.statement, nameRecord = signed.value.nameRecord),
                )
            }
        })
    }

    /**
     * The `rekey` statements the module asks this device for: each
     * signed for the state the one before left, until [isRekeyNeeded] says none is. The writer is
     * asked once whatever the question says, so that a device that may not sign one is refused
     * for its reason; nothing to do is [NativeHostAnswer.Signed] with no statement.
     */
    fun rekey(
        database: Database,
        accountId: String,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(
        database = database,
        accountId = accountId,
        seed = seed,
        now = now,
        allowNone = true,
        after = after,
    ) { store, person, sources ->
        rekeys(store, person, sources, askFirst = true)
    }

    /**
     * `true` where a `rekey` signed now on this device would carry something (`write.isRekeyNeeded`):
     * the question the app asks with no password, inside the caller's transaction. False where
     * the account is not there, has an unsupported format, or the device is not an active device of
     * a shareable account's host, or its build is below the account's minimum version.
     */
    fun isRekeyNeeded(
        database: Database,
        accountId: String,
    ): Boolean {
        // A build below the account's minimum version signs no `rekey`.
        val store = storeOf(database, accountId)?.takeIf { !it.isBelowMinimum() } ?: return false
        return isRekeyNeeded(store.statements(), store.storedKeys())
    }

    /**
     * One `rekey` after another, each made once the one before is taken, while the module asks
     * for one; with [askFirst], the first is asked of the writer whatever the question says.
     */
    private fun rekeys(
        store: NativeAccountStore,
        person: PersonSigner,
        sources: SealingSources,
        askFirst: Boolean = false,
    ): Sequence<() -> Signed<NativeSigned?>> = sequence {
        var count = 0
        while ((askFirst && count == 0) || isRekeyNeeded(store.statements(), sources.keysWithSecret())) {
            // Read as the command's answer, which rolls everything back.
            if (count++ >= rekeyLimit) throw Answered(NativeHostAnswer.Refused(null))
            yield {
                when (val signed = hosts.rekey(store.statements(), person, sources)) {
                    is Signed.Refused -> signed

                    is Signed.Done -> Signed.Done(
                        signed.value.statement?.let { NativeSigned(it, signed.value.newKeys) },
                    )
                }
            }
        }
    }

    /**
     * The bytes of the account's `genesis`, which the writer checks the signer's key against;
     * none, which the writer refuses, where the device keeps none.
     */
    private fun genesisOf(store: NativeAccountStore): ByteArray =
        store.statementBytes(store.account.host) ?: ByteArray(0)

    /**
     * A `deviceRemove` of [device], one of the person's own active devices, this one or
     * another, with the report that it is [lost] or without: the module's
     * writer makes it for the state as it is under the lock, and refuses `lost` on the device it
     * removes. [after] runs in the same transaction once the rows are rebuilt: the caller closes
     * the sessions there (a removal acts on sessions at once).
     */
    @Suppress("LongParameterList") // The device, how it went, the person's seed, and the transaction.
    fun removeDevice(
        database: Database,
        accountId: String,
        device: Id,
        lost: Boolean,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, _ ->
        sequenceOf({ writer.deviceRemove(store.statements(), device, lost, person).signed() })
    }

    /**
     * What a removal of [target] would be if this device signed it now: the module's plan for
     * the state inside the caller's transaction, with no password, and what the device holds of
     * the chains it covers ([NativeRemovalPreview]).
     */
    fun previewRemoval(
        database: Database,
        accountId: String,
        target: RemovalTarget,
    ): NativeRemovalPreviewAnswer {
        val store = storeOf(database, accountId) ?: return NativeRemovalPreviewAnswer.NoAccount
        if (store.isBelowMinimum()) return NativeRemovalPreviewAnswer.Refused(StatementRefusal.BelowMinimum)
        store.cutRefusal(target)?.let { return it }
        return preview(database, store, store, target)
    }

    // A report stops sync alone. Another cut can narrow history, even when the preview looks the same.
    private fun NativeAccountStore.cutRefusal(target: RemovalTarget): NativeRemovalPreviewAnswer? {
        if (target !is RemovalTarget.DeviceCut) return null
        val state = giverState().state
        val owner = state.devices[target.device]?.person ?: return null
        return when {
            state.people[owner] != true -> NativeRemovalPreviewAnswer.Refused(StatementRefusal.NoSuchPerson)
            state.countingOf<DeviceCut>().any { it.device == target.device } -> NativeRemovalPreviewAnswer.AlreadyCut
            else -> null
        }
    }

    /**
     * What a lost report of [device] ([reportLost]) would sign now: the `deviceCut` the module
     * plans for the state as it will be once the `deviceRemove` signed before it is taken
     * ([withLostReport]), one statement number later, so that its mark is the one the command
     * makes whenever nothing else changed. Refused for the reasons that `deviceRemove` is.
     */
    fun previewLost(
        database: Database,
        accountId: String,
        device: Id,
    ): NativeRemovalPreviewAnswer {
        val store = storeOf(database, accountId) ?: return NativeRemovalPreviewAnswer.NoAccount
        if (store.isBelowMinimum()) return NativeRemovalPreviewAnswer.Refused(StatementRefusal.BelowMinimum)
        val questions = when (val lost = afterLost(store, device)) {
            is Planned.Refused -> return NativeRemovalPreviewAnswer.Refused(lost.reason)
            is Planned.Ready -> lost.plan
        }
        return preview(database, store, questions, RemovalTarget.DeviceCut(device))
    }

    /** The preview of a removal of [target], planned from [questions], which are [store]'s or stand in for them. */
    private fun preview(
        database: Database,
        store: NativeAccountStore,
        questions: GiveQuestions,
        target: RemovalTarget,
    ): NativeRemovalPreviewAnswer = when (val planned = hosts.plan(questions, target)) {
        is Planned.Refused -> NativeRemovalPreviewAnswer.Refused(planned.reason)

        is Planned.Ready -> if (cutsItself(store, target)) {
            NativeRemovalPreviewAnswer.CutsItself
        } else {
            val held = questions.statements()
            val after = removalStandIn(held, store.storedKeys(), planned.plan, crypto)
            val outcome = removalOutcome(held, after, planned.plan)
            NativeRemovalPreviewAnswer.Ready(
                removalPreview(database, store, held, planned.plan, outcome),
            )
        }
    }

    /**
     * A removal of [target] by the host, a `revoke`, a `personRemove` or a `deviceCut`, for the
     * plan whose [mark] the host saw ([previewRemoval]). Under the lock the plan is made again
     * from the state as it is; where its mark is not [mark], nothing is signed and the answer is
     * [NativeHostAnswer.PlanChanged]. Else the module's writer signs that plan, it is taken and
     * its keys stored ([take]), and the `rekey` statements the module asks for once it is taken
     * follow in the same transaction, as after a grant ([rekeys]): at their bound everything is
     * rolled back, the removal too. [after] runs last, once nothing can refuse: the caller closes
     * the sessions there. A `deviceCut` of this very device is not signed
     * ([NativeHostAnswer.CutsItself]).
     */
    @Suppress("LongParameterList") // What is removed, the plan seen, the person's seed, and the transaction.
    fun remove(
        database: Database,
        accountId: String,
        target: RemovalTarget,
        mark: NativeRemovalMark,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, sources ->
        sequence {
            yield { removal(store, target, mark, person, sources) }
            yieldAll(rekeys(store, person, sources))
        }
    }

    /**
     * A device of the person's own reported lost, in an account they host (in their own account
     * "lost" also signs the host's `deviceCut`): its `deviceRemove` with `lost`, then the
     * `deviceCut` of the plan whose [mark] the host saw ([previewLost]), then the `rekey`
     * statements the module asks for, as after any removal ([remove]), in one transaction: all or
     * none. The plan is checked before anything is signed, against the state the `deviceRemove`
     * will leave, and again as the cut is signed.
     */
    @Suppress("LongParameterList") // The device, the plan seen, the person's seed, and the transaction.
    fun reportLost(
        database: Database,
        accountId: String,
        device: Id,
        mark: NativeRemovalMark,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(database, accountId, seed, now, after = after) { store, person, sources ->
        val cut = RemovalTarget.DeviceCut(device)
        sequence {
            yield {
                val refusal = when (val lost = afterLost(store, device)) {
                    is Planned.Refused -> lost.reason
                    is Planned.Ready -> planRefusal(store, lost.plan, cut, mark)
                }
                when (refusal) {
                    null -> writer.deviceRemove(store.statements(), device, lost = true, person).signed()
                    else -> Signed.Refused(refusal)
                }
            }
            yield { removal(store, cut, mark, person, sources) }
            yieldAll(rekeys(store, person, sources))
        }
    }

    /**
     * The questions of [store] as they will be once the `deviceRemove` of [device] with `lost`
     * that [reportLost] signs first is taken ([withLostReport]); refused, as the writer refuses
     * that `deviceRemove`, where it would not be signed.
     */
    private fun afterLost(
        store: NativeAccountStore,
        device: Id,
    ): Planned<GiveQuestions> {
        val held = store.statements()
        val own = held.device
        val state = AccountState.of(store.statementHoldings())
        val refusal = when {
            own == null -> StatementRefusal.NotEnrolled
            !state.isActive(own) -> StatementRefusal.Stopped
            !state.isActiveDeviceOf(device, held.person) -> StatementRefusal.NoSuchDevice
            device == own -> StatementRefusal.LostOnItself
            else -> null
        }
        if (refusal != null) return Planned.Refused(refusal)
        return Planned.Ready(store.asking(withLostReport(held, device, crypto)))
    }

    /** `true` where [target] is a `deviceCut` of the device of [store], the one that would sign it. */
    private fun cutsItself(
        store: NativeAccountStore,
        target: RemovalTarget,
    ): Boolean = target is RemovalTarget.DeviceCut && target.device == store.statements().device

    /** The mark of [plan], planned from [held] where the device stores the secrets of [withSecret]. */
    private fun markOf(
        held: StatementsHeld,
        withSecret: Set<CollectionKey>,
        plan: RemovalPlan,
    ): NativeRemovalMark = plan.mark(removalOutcome(held, removalStandIn(held, withSecret, plan, crypto), plan))

    /**
     * Why a removal of [target] for the plan of [mark] is not signed now, planned from
     * [questions], [store]'s or what stands in for them: the writer refuses to plan it; or,
     * thrown, a `deviceCut` of this device ([NativeHostAnswer.CutsItself]), or a plan whose mark
     * is another ([NativeHostAnswer.PlanChanged]). Null where it may be signed.
     */
    private fun planRefusal(
        store: NativeAccountStore,
        questions: GiveQuestions,
        target: RemovalTarget,
        mark: NativeRemovalMark,
    ): StatementRefusal? = when (val planned = hosts.plan(questions, target)) {
        is Planned.Refused -> planned.reason

        is Planned.Ready -> {
            if (cutsItself(store, target)) throw Answered(NativeHostAnswer.CutsItself)
            if (markOf(questions.statements(), store.storedKeys(), planned.plan) != mark) {
                throw Answered(NativeHostAnswer.PlanChanged)
            }
            null
        }
    }

    /** [planRefusal] and [HostStatementWriter.remove] plan from the same state in this transaction. */
    private fun removal(
        store: NativeAccountStore,
        target: RemovalTarget,
        mark: NativeRemovalMark,
        person: PersonSigner,
        sources: SealingSources,
    ): Signed<NativeSigned> {
        if (store.cutRefusal(target) != null) throw Answered(NativeHostAnswer.PlanChanged)
        planRefusal(store, store, target, mark)?.let { return Signed.Refused(it) }
        return hosts.remove(store, target, person, sources).signedRemoval()
    }

    /**
     * What [change] would sign if this device signed it now ([accessPlan]), read inside the
     * caller's transaction with no password.
     */
    fun previewAccess(
        database: Database,
        accountId: String,
        change: NativeAccessChange,
    ): NativeAccessPreviewAnswer {
        val store = storeOf(database, accountId) ?: return NativeAccessPreviewAnswer.NoAccount
        if (store.isBelowMinimum()) return NativeAccessPreviewAnswer.Refused(StatementRefusal.BelowMinimum)
        return when (val planned = accessPlan(database, store, hosts, crypto, change)) {
            is Planned.Refused -> NativeAccessPreviewAnswer.Refused(planned.reason)
            is Planned.Ready if planned.plan.isEmpty -> NativeAccessPreviewAnswer.Unchanged
            is Planned.Ready -> NativeAccessPreviewAnswer.Ready(accessPreview(database, store, planned.plan))
        }
    }

    /**
     * Gives a guest the access of [change] and no other, for the statements whose [mark] the host
     * saw ([previewAccess]): the `grant`, each `revoke`, and the `rekey` statements the module
     * asks for after them, in one transaction: all or none. Under the lock the change is planned
     * again before anything is signed; where its mark is not [mark], or where there is nothing
     * left to sign, the answer is [NativeHostAnswer.PlanChanged]. Each `revoke` is planned once
     * more as it is signed, and is the one planned before. Where the guest does not have the
     * access of [change] in the end, everything is rolled back. [after] is as in [remove].
     */
    @Suppress("LongParameterList") // The change, the plan seen, the person's seed, and the transaction.
    fun changeAccess(
        database: Database,
        accountId: String,
        change: NativeAccessChange,
        mark: NativeAccessMark,
        seed: ByteArray,
        now: Instant,
        after: (NativeAccountStore) -> Unit = {},
    ): NativeHostAnswer = sign(
        database,
        accountId,
        seed,
        now,
        after = after,
        finish = { store, _ -> NativeHostAnswer.Refused(null).takeIf { !store.hasAccess(change) } },
    ) { store, person, sources ->
        val plan = (accessPlan(database, store, hosts, crypto, change) as? Planned.Ready)?.plan
        if (plan == null || plan.isEmpty || plan.mark != mark) throw Answered(NativeHostAnswer.PlanChanged)
        sequence {
            val level = change.level
            if (level != null && plan.grants) {
                yield {
                    hosts.grant(store.statements(), change.collection, change.person, level, person, sources)
                        .signedGrant()
                }
            }
            val signed = HashMap<Id, Id>()
            for (revoke in plan.revokes) {
                yield {
                    revocation(store, revoke.plan.after(signed), person, sources)
                        .also { if (it is Signed.Done) signed[revoke.standIn] = it.value.statement.statement.id }
                }
            }
            yieldAll(rekeys(store, person, sources))
        }
    }

    /** The removal of [plan], which the module's writer must plan now as it is; else [NativeHostAnswer.PlanChanged]. */
    private fun revocation(
        store: NativeAccountStore,
        plan: RemovalPlan,
        person: PersonSigner,
        sources: SealingSources,
    ): Signed<NativeSigned> {
        val current = (hosts.plan(store, plan.target) as? Planned.Ready)?.plan
        if (current?.decided() != plan.decided()) throw Answered(NativeHostAnswer.PlanChanged)
        return hosts.remove(store, plan.target, person, sources).signedRemoval()
    }

    /**
     * Takes [signed], statements this device's person signed, one after the other, inside the
     * caller's transaction, as every statement the device signs is taken: by the module's taking
     * rule; then the keybox of it for this device's person that the rules read is opened and its
     * keys stored, as an arrival's are (`NativeAccountStore.storeKeysOf`), and every key it
     * declares that the writer handed back, and any name or shared icon record it names.
     * If the statement or its icon cannot be stored, returns `false` and the caller rolls
     * back. The secrets are not wiped here.
     */
    internal fun take(
        store: NativeAccountStore,
        signed: NativeSigned,
        now: Instant,
    ): Boolean {
        if (store.takeStatement(signed.statement.bytes, now) != StatementAnswer.Take) return false
        val id = signed.statement.statement.id
        store.storeKeysOf(id)
        signed.newKeys.forEach { store.storeKey(it.collection, it.key.id, it.key.secret) }
        val record = signed.nameRecord
        if (record != null) store.storeNameRecord(record)
        val icon = signed.iconRecord
        return icon == null || store.vaultIcons.take(listOf(icon)) { _, _ -> true }
    }

    /**
     * Takes [signed], which the person's key signed outside this signer (an invitation's
     * `personAdd`), as [sign] takes what it signs ([take]), and brings the rows up to date,
     * inside the caller's transaction: a `personAdd` as [sign] does, through the statement
     * planner; any other statement by a rebuild. `false` where the rules do not take one: the
     * caller rolls back.
     */
    internal fun takeAndRebuild(
        database: Database,
        store: NativeAccountStore,
        signed: NativeSigned,
        now: Instant,
    ): Boolean {
        if (!take(store, signed, now)) return false
        val rows = NativeAccountRows(database, store, primitives)
        val statement = signed.statement.statement
        // Only an invitation's `personAdd` is known to add a statement and lose nothing.
        if (statement is PersonAdd) {
            rows.rebuildAfterStatements(now, listOf(statement.id))
        } else {
            rows.rebuildAdaptive(now)
        }
        return true
    }

    /**
     * Thrown where the rows answer before anything is made, or where the `rekey` statements do not
     * end: caught in [sign], which answers [answer], rolling back what was signed.
     */
    private class Answered(val answer: NativeHostAnswer) : RuntimeException("Nothing is signed.")

    /**
     * The store of the account [accountId], in a supported format, inside the caller's
     * transaction; given that [transaction], it takes the statements from the vault's snapshots.
     */
    private fun storeOf(
        database: Database,
        accountId: String,
        transaction: TransactionCallbacks? = null,
    ): NativeAccountStore? = database.nativeAccountToken(accountId)
        ?.let { token ->
            NativeAccountStore(database, token, primitives, shared = transaction?.let { snapshots?.within(it) })
        }

    /**
     * Signs what [statements] makes, one at a time, each taken ([take]) before the next is made,
     * so that each names the one before it and is planned from the state it left; then rebuilds
     * the rows. A maker that gives no statement ends the run. Where none was signed, the answer
     * is a refusal with no reason, unless [allowNone]. [finish] runs in the same transaction once
     * the rows are rebuilt; an answer it gives rolls everything back. [after], where something
     * was signed, is the last thing in the transaction, once nothing can refuse any more: what it
     * tells the sessions is of statements that are stored.
     */
    // The account, the seed, and the steps around the signing.
    @Suppress("LongParameterList", "CyclomaticComplexMethod")
    private fun sign(
        database: Database,
        accountId: String,
        seed: ByteArray,
        now: Instant,
        allowNone: Boolean = false,
        after: (NativeAccountStore) -> Unit = {},
        finish: (NativeAccountStore, List<Id>) -> NativeHostAnswer? = { _, _ -> null },
        statements: (NativeAccountStore, PersonSigner, SealingSources) -> Sequence<() -> Signed<NativeSigned?>>,
    ): NativeHostAnswer = database.transactionWithResult {
        val store = storeOf(database, accountId, this) ?: return@transactionWithResult NativeHostAnswer.NoAccount
        // A build below the account's minimum version signs nothing, by the state now.
        if (store.isBelowMinimum()) {
            return@transactionWithResult NativeHostAnswer.Refused(StatementRefusal.BelowMinimum)
        }
        val keys = store.personKeys(store.person)
            ?: return@transactionWithResult NativeHostAnswer.Refused(StatementRefusal.NotHost)
        if (PublicBytes(crypto.ed25519PublicKey(seed)) != keys.signKey) {
            return@transactionWithResult NativeHostAnswer.WrongPassword
        }
        val person = PersonSigner(nativePersonSigningKey(primitives, seed), keys.signKey, keys.sealKey, keys.pqSignKey)
        NativeSealingSources(store).use { sources ->
            val made = try {
                statements(store, person, sources)
            } catch (answered: Answered) {
                return@transactionWithResult answered.answer
            }
            val ids = mutableListOf<Id>()
            try {
                for (make in made) {
                    val signed = when (val result = make()) {
                        is Signed.Done -> result.value ?: break
                        is Signed.Refused -> rollback(NativeHostAnswer.Refused(result.reason))
                    }
                    val taken = try {
                        for (page in signed.pages) {
                            if (!take(store, NativeSigned(page), now)) rollback(NativeHostAnswer.Refused(null))
                            ids += page.statement.id
                        }
                        take(store, signed, now)
                    } finally {
                        signed.wipe()
                    }
                    if (!taken) rollback(NativeHostAnswer.Refused(null))
                    ids += signed.statement.statement.id
                }
            } catch (answered: Answered) {
                rollback(answered.answer)
            }
            if (ids.isEmpty() && !allowNone) return@transactionWithResult NativeHostAnswer.Refused(null)
            if (ids.isNotEmpty()) {
                NativeAccountRows(database, store, primitives).rebuildAfterStatements(now, ids)
            }
            finish(store, ids)?.let { rollback(it) }
            // Last: nothing after it refuses, so the sessions are told only of what is stored.
            if (ids.isNotEmpty()) {
                after(store)
            }
            NativeHostAnswer.Signed(ids)
        }
    }
}

/** A signed statement of the writer, with nothing beside it. */
private fun Signed<FinishedStatement>.signed(): Signed<NativeSigned> = when (this) {
    is Signed.Refused -> this
    is Signed.Done -> Signed.Done(NativeSigned(value))
}

/** Who is given access where the user picked the row [target]. */
private fun NativeSharingSubject.personOf(target: Id): Id = when (this) {
    is NativeSharingSubject.Guest -> person
    NativeSharingSubject.NewCollection, is NativeSharingSubject.Collection -> target
}

/** To what they are given access; [created] is the collection the same command made. */
private fun NativeSharingSubject.collectionOf(
    target: Id,
    created: Id?,
): Id = when (this) {
    NativeSharingSubject.NewCollection -> checkNotNull(created)
    is NativeSharingSubject.Guest -> target
    is NativeSharingSubject.Collection -> collection
}

private fun AccountState.grantsApplied(
    selected: Map<Id, GrantLevel>,
    subject: NativeSharingSubject,
    created: Id?,
): Boolean = selected.all { (target, level) ->
    val access = accessOf(subject.personOf(target), subject.collectionOf(target, created))
    access == AccessLevel.Edit || (level == GrantLevel.View && access == AccessLevel.View)
}

/** A signed removal, with the keys it declares. */
private fun Signed<SignedRemoval>.signedRemoval(): Signed<NativeSigned> = when (this) {
    is Signed.Refused -> this
    is Signed.Done -> Signed.Done(NativeSigned(value.statement, value.newKeys, pages = value.pages))
}

private fun Signed<Granted>.signedGrant(): Signed<NativeSigned> = when (this) {
    is Signed.Refused -> this
    is Signed.Done -> Signed.Done(NativeSigned(value.statement))
}
