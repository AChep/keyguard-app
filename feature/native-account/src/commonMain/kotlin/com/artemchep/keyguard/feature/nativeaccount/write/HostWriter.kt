package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GrantFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.KIT_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyRecord
import com.artemchep.keyguard.feature.nativeaccount.codec.KeySecret
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KindFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PQ_SIGN_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RekeyFields
import com.artemchep.keyguard.feature.nativeaccount.codec.RenameFields
import com.artemchep.keyguard.feature.nativeaccount.codec.SEALING_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.SIGN_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.matches
import com.artemchep.keyguard.feature.nativeaccount.codec.nameFits
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * What the caller hands the writer for what it seals. Every array it hands stays the caller's,
 * which keeps and wipes it: the writer copies each array as it receives it, works only on its
 * copy, and wipes its copies.
 */
interface SealingSources {
    /**
     * The bytes of the `genesis` or `personAdd` that made [person], as the device keeps them;
     * null where it keeps none. A person's sealing key comes only from these, and the signer's
     * public key is checked against the account's `genesis`: the writer checks their size and
     * id before it reads them, then their kind, signature and keys.
     */
    fun personStatement(person: Id): ByteArray?

    /**
     * The keys the device holds whose secret the caller has (a keybox that opened to a secret
     * that matches). Asked once a statement: every decision about a key the device holds goes by
     * it, and each secret is still checked when it is used.
     */
    fun keysWithSecret(): Set<CollectionKey>

    /** The secret of [key], a key the device holds; null where the caller has none. */
    fun keySecret(key: CollectionKey): ByteArray?
}

/**
 * The public keys an invitee's device made, which a `personAdd` carries: its Ed25519 and
 * ML-DSA-65 signing keys, its sealing key and its kit's commitment.
 */
data class Invitee(
    val signKey: PublicBytes,
    val sealKey: PublicBytes,
    val kit: PublicBytes,
    val pqSignKey: PublicBytes,
) {
    /** The keys the invitee's signatures are checked under. */
    val publicKey: PersonPublicKey get() = PersonPublicKey(signKey, pqSignKey)
}

/** A statement that names a new name record (`personAdd`, `rename`): the record's bytes and id, to store beside it. */
class Named(
    val statement: FinishedStatement,
    val nameRecord: ByteArray,
    val nameRecordId: Id,
)

/** A key a statement declares, and its secret, the caller's to store and wipe. */
class NewKey(
    val collection: Id,
    val key: KeySecret,
)

/**
 * A signed `grant`.
 *
 * @property sealed the keys its keybox seals to the person, by the sealing rule.
 * @property leftToRekey keys the rule lets it seal that did not fit: a `rekey` carries them.
 * @property noSecret keys the rule lets it seal whose secret the caller did not have, or had
 * one that does not match the key: not sealed.
 */
class Granted(
    val statement: FinishedStatement,
    val sealed: List<CollectionKey>,
    val leftToRekey: List<CollectionKey>,
    val noSecret: List<CollectionKey>,
)

/**
 * What a `rekey` did. [statement] is null where there was nothing to do: no statement is
 * signed then.
 *
 * @property keys what it carries, as planned.
 * @property newKeys the keys it declares, with their secrets.
 * @property more what the device's state asks did not all fit one statement: once this one is
 * taken, another `rekey` carries more.
 * @property noSecret keys the caller said it has ([SealingSources.keysWithSecret]) and that
 * the `rekey` needed, whose secret it then did not give, or gave one that does not match the
 * key: counted as not held, so not sealed, and no reason not to make a new key.
 */
class Rekeyed(
    val statement: FinishedStatement?,
    val keys: KeysPlan,
    val newKeys: List<NewKey>,
    val more: Boolean,
    val noSecret: List<CollectionKey>,
)

/** A signed removal: the [plan] of the state it was signed from, and the secrets of its new keys. */
class SignedRemoval(
    val plan: RemovalPlan,
    val statement: FinishedStatement,
    val newKeys: List<NewKey>,
    val pages: List<FinishedStatement> = emptyList(),
)

/** What planning gives: the plan, or why nothing would be signed. */
sealed interface Planned<out T> {
    class Ready<out T>(val plan: T) : Planned<T>

    data class Refused(val reason: StatementRefusal) : Planned<Nothing>
}

/**
 * The statements only the host signs, beside [StatementWriter]'s: `personAdd`, `rename`,
 * `grant`, `rekey`, and the three removals that carry cut-offs, `revoke`, `personRemove` and
 * `deviceCut`. Each is signed by an active device of the host, from the state it is handed,
 * with the public key the account's `genesis` carries, and read back and checked as
 * [StatementWriter] does. A removal has a plan, answered from the state with no key, and a
 * signing, which plans again from the state it is handed and signs that: nothing else signs a
 * plan.
 */
@Suppress("TooManyFunctions") // One function for each statement, its plan, and the sealing they share.
class HostStatementWriter internal constructor(
    private val primitives: Primitives,
    /** The most bytes a removal is: [REMOVAL_LIMIT], or less for a test. */
    private val removalLimit: Int = REMOVAL_LIMIT,
    /** How a secret the caller hands is copied, the writer's own copy: a test watches the copies. */
    private val copySecret: (ByteArray) -> ByteArray,
) {
    constructor(primitives: Primitives) : this(primitives, REMOVAL_LIMIT, { it.copyOf() })

    /**
     * A writer whose removals are at most [removalLimit] bytes, which is at most [REMOVAL_LIMIT]:
     * for a test of the app that has a removal leave out what a removal the test can stage
     * would carry whole. Fitting and signing are as with [REMOVAL_LIMIT], to the smaller bound;
     * nothing in the app makes such a writer.
     */
    constructor(primitives: Primitives, removalLimit: Int) : this(primitives, removalLimit, { it.copyOf() }) {
        require(removalLimit in 1..REMOVAL_LIMIT) { "A removal is at most $REMOVAL_LIMIT bytes." }
    }

    private val writer = StatementWriter(primitives)
    private val keys = CollectionKeys(primitives)
    private val names = NameRecords(primitives)
    private val signatures = Signatures(primitives)

    /**
     * A `personAdd`: the [invitee]'s public keys, each checked
     * as the format asks of public keys that arrive, and a new name record of [name], whose
     * id the statement carries. [genesis] is the account's `genesis`, as the device keeps it.
     */
    fun personAdd(
        statements: StatementsHeld,
        invitee: Invitee,
        name: String,
        person: PersonSigner,
        genesis: ByteArray,
    ): Signed<Named> {
        val refusal = hostKindRefusal(statements, inPrivate = false) ?: when {
            !nameFits(name) -> StatementRefusal.NameTooLong
            !isUsable(invitee) -> StatementRefusal.UnusableKey
            else -> signerRefusal(statements, person, genesis)
        }
        if (refusal != null) return Signed.Refused(refusal)
        return named(name) { record ->
            PersonAddFields(invitee.signKey, invitee.sealKey, record, invitee.kit, invitee.pqSignKey)
        }.sign(statements, person)
    }

    /**
     * A `rename`: a new name record of [name] for [of], an active
     * person. [genesis] is the account's `genesis`, as the device keeps it.
     */
    fun rename(
        statements: StatementsHeld,
        of: Id,
        name: String,
        person: PersonSigner,
        genesis: ByteArray,
    ): Signed<Named> {
        val refusal = hostKindRefusal(statements, inPrivate = false) ?: when {
            statements.state.people[of] != true -> StatementRefusal.NoSuchPerson
            !nameFits(name) -> StatementRefusal.NameTooLong
            else -> signerRefusal(statements, person, genesis)
        }
        if (refusal != null) return Signed.Refused(refusal)
        return named(name) { record -> RenameFields(of, record) }.sign(statements, person)
    }

    /**
     * A `grant` of [level] on [collection] to [to]: with one keybox for the
     * person, of the keys the sealing rule ([sealableKeys]) lets this device seal and whose
     * secret the caller has ([SealingSources.keysWithSecret]); the person has access once it
     * counts, or it is refused. As many as fit, by key; the rest are left to a `rekey`. A grant
     * that may seal nothing yet carries no keys part.
     */
    @Suppress("LongParameterList", "ReturnCount") // What is granted, to whom, with what; refusals return early.
    fun grant(
        statements: StatementsHeld,
        collection: Id,
        to: Id,
        level: GrantLevel,
        person: PersonSigner,
        sources: SealingSources,
    ): Signed<Granted> {
        grantRefusal(statements, collection, to)?.let { return Signed.Refused(it) }
        signerRefusal(statements, person, sources)?.let { return Signed.Refused(it) }
        val keyState = statements.keys
        val sealable = sealableKeys(statements, keyState, collection, to)
        val said = sources.keysWithSecret()
        val secrets = takeSecrets(sealable.filter { it in said }, keyState, sources)
        try {
            val withSecret = sealable.filter { it in secrets }
            val sealed = fittingKeys(statements, collection, to, level, withSecret)
            val box = if (sealed.isEmpty()) {
                null
            } else {
                val sealKey = sealKeyOf(to, statements, person, sources)
                    ?: return Signed.Refused(StatementRefusal.PersonKeyUnknown)
                keys.sealKeybox(
                    acct = statements.account.host,
                    person = to,
                    sealKey = sealKey,
                    keys = sealed.map { KeySecret(it.key, secrets.of(it)) }.sortedBy { it.id },
                )
            }
            val part = box?.let { KeysFields(emptyList(), emptyList(), listOf(it)) } ?: KeysFields.None
            return when (val signed = writer.sign(statements, GrantFields(collection, to, level, part), person)) {
                is Signed.Refused -> signed

                is Signed.Done -> Signed.Done(
                    Granted(
                        statement = signed.value,
                        sealed = sealed,
                        leftToRekey = withSecret.drop(sealed.size),
                        noSecret = sealable.filter { it !in secrets },
                    ),
                )
            }
        } finally {
            secrets.wipe()
        }
    }

    /**
     * The keys [grant] seals of those whose secrets the caller has, [withSecret], where each of the
     * secrets checks: what a grant that is not signed yet will hold.
     */
    fun grantKeys(
        statements: StatementsHeld,
        collection: Id,
        to: Id,
        level: GrantLevel,
        withSecret: Set<CollectionKey>,
    ): List<CollectionKey> {
        val sealable = sealableKeys(statements, statements.keys, collection, to).filter { it in withSecret }
        return fittingKeys(statements, collection, to, level, sealable)
    }

    /** As many of [keys], in their order, as fit a `grant` of [level] on [collection] to [to]. */
    private fun fittingKeys(
        statements: StatementsHeld,
        collection: Id,
        to: Id,
        level: GrantLevel,
        keys: List<CollectionKey>,
    ): List<CollectionKey> {
        val count = largestFitting(keys.size) { count ->
            val plan = keysPlan(statements, emptyList(), mapOf(to to keys.take(count).map(PlannedKey::Held)))
            size(statements, GrantFields(collection, to, level, plan.standIn())) <= OBJECT_LIMIT
        }
        return keys.take(count)
    }

    /**
     * A `rekey`: what [planRekey] gives of the keys whose secret the caller has, and as much
     * of it as fits one statement, collection by collection: a collection's new key with the
     * host's keybox for it first, then each reader's keys of that collection, key by key.
     * Nothing to do is an answer with no statement.
     *
     * The secrets come first: of the keys the caller says it has
     * ([SealingSources.keysWithSecret]), each that the plan could read, an open key of a
     * collection or one it would seal, is asked for once and checked against its key; the plan
     * is made of those that checked. A key whose secret is not there counts as not held
     * ([Rekeyed.noSecret]): where no open key is left of a collection, a new one is made.
     */
    @Suppress("ReturnCount") // Every refusal returns before anything is signed.
    fun rekey(
        statements: StatementsHeld,
        person: PersonSigner,
        sources: SealingSources,
    ): Signed<Rekeyed> {
        hostKindRefusal(statements, inPrivate = false)?.let { return Signed.Refused(it) }
        signerRefusal(statements, person, sources)?.let { return Signed.Refused(it) }
        val state = statements.state
        val keyState = statements.keys
        val said = sources.keysWithSecret()
        val open = keyState.held.filter { it in said && it !in keyState.closed && it.collection in state.collections }
        val sealed = planRekey(statements, said).boxes.flatMap { it.keys }.filterIsInstance<PlannedKey.Held>()
        val needed = (open + sealed.map { it.key }).distinct().sortedWith(compareBy({ it.collection }, { it.key }))
        val secrets = takeSecrets(needed, keyState, sources)
        try {
            val noSecret = needed.filter { it !in secrets }
            val whole = planRekey(statements, secrets.keys)
            val units = rekeyUnits(whole, statements.account.host)
            val plan = { count: Int -> rekeyPlan(statements, units.take(count)) }
            val count = largestFitting(units.size) { size(statements, RekeyFields(plan(it).standIn())) <= OBJECT_LIMIT }
            if (units.isNotEmpty() && count == 0) return Signed.Refused(StatementRefusal.TooLarge)
            val chosen = plan(count)
            if (chosen.isEmpty) return Signed.Done(Rekeyed(null, chosen, emptyList(), more = false, noSecret))
            val made = seal(statements, chosen, person, sources, secrets)
                ?: return Signed.Refused(StatementRefusal.PersonKeyUnknown)
            return made.signing { fields ->
                when (val signed = writer.sign(statements, RekeyFields(fields), person)) {
                    is Signed.Refused -> signed

                    is Signed.Done -> Signed.Done(
                        Rekeyed(signed.value, chosen, made.newKeys, count < units.size, noSecret),
                    )
                }
            }
        } finally {
            secrets.wipe()
        }
    }

    /**
     * The plan of a removal of [target] from the state of [questions], with no key and no
     * secret: what its cut-offs name, what it seals to whom, what it leaves out to fit
     * [REMOVAL_LIMIT] (or the writer's smaller bound), and whether it needs separate pages.
     * What the app shows before the host signs.
     */
    fun plan(
        questions: GiveQuestions,
        target: RemovalTarget,
    ): Planned<RemovalPlan> = plan(questions.statements(), questions, target, forced = null)

    /**
     * Plans the removal from [statements], fitting it to the writer's bound; or, where [forced]
     * is given, leaving out what it says and refused where that does not fit. An unpaged
     * removal names as many ids in `prev` as fit beside it.
     */
    @Suppress("ReturnCount") // A refusal, or a plan that does not fit, returns early.
    private fun plan(
        statements: StatementsHeld,
        questions: GiveQuestions,
        target: RemovalTarget,
        forced: Leaving?,
    ): Planned<RemovalPlan> {
        removalRefusal(statements, target)?.let { return Planned.Refused(it) }
        val draft = draft(statements, questions, target)
        val basis = statementBasis(statements)
        val sized = { plan: RemovalPlan ->
            val fields = plan.fields(plan.keys.standIn())
            val final = basis.afterPages(plan.pages.size.toULong())
            // A page id has the same encoded length as the account id.
            val prev = if (plan.pages.isEmpty()) emptyList() else listOf(statements.account.host)
            writer.size(statements, fields, prev, final)
        }
        val content = if (forced == null) {
            draft.fit(removalLimit, sized)
        } else {
            draft.plan(forced, sized).takeIf { it.size <= removalLimit }
        }
        if (content != null && content.pages.isNotEmpty()) return Planned.Ready(content)
        val kind = content?.fields(content.keys.standIn())
        val prev = kind?.let { writer.prevThatFits(statements, it, removalLimit) }
        if (content == null || kind == null || prev == null) return Planned.Refused(StatementRefusal.TooLarge)
        return Planned.Ready(content.copy(prev = prev, size = writer.size(statements, kind, prev)))
    }

    /**
     * Plans a removal of [target] from the state of [questions] as it is now ([plan]), and
     * signs what that plan says: never a plan made earlier, whose state may have moved on. The
     * answer carries the plan it signed and the final statement's size. For a paged removal
     * the writer fills in `prev` with the last signed page's id (see [RemovalPlan.prev]).
     */
    fun remove(
        questions: GiveQuestions,
        target: RemovalTarget,
        person: PersonSigner,
        sources: SealingSources,
    ): Signed<SignedRemoval> = remove(questions, target, person, sources, forced = null)

    /**
     * [remove], where the plan leaves out what [forced] says instead of what fitting it would:
     * for a removal that leaves out more than it must, as the model's `overflow` and `defer`
     * do. The plan is still made here, from the state of [questions] as it is now.
     */
    @Suppress("ReturnCount") // Every refusal returns before anything is signed.
    internal fun remove(
        questions: GiveQuestions,
        target: RemovalTarget,
        person: PersonSigner,
        sources: SealingSources,
        forced: Leaving?,
    ): Signed<SignedRemoval> {
        val statements = questions.statements()
        val plan = when (val planned = plan(statements, questions, target, forced)) {
            is Planned.Refused -> return Signed.Refused(planned.reason)
            is Planned.Ready -> planned.plan
        }
        signerRefusal(statements, person, sources)?.let { return Signed.Refused(it) }
        val pages = when (val result = writer.signPages(statements, plan, person)) {
            is Signed.Refused -> return result
            is Signed.Done -> result.value
        }
        val tail = pages.lastOrNull()?.statement?.id
        val final = statementBasis(statements).afterPages(pages.size.toULong())
        val made = seal(statements, plan.keys, person, sources, HeldSecrets.None)
            ?: return Signed.Refused(StatementRefusal.PersonKeyUnknown)
        return made.signing { fields ->
            val prev = tail?.let(::listOf) ?: plan.prev
            val kind = plan.fields(fields, tail)
            when (val signed = writer.signWith(statements, kind, prev, person, removalLimit, final)) {
                is Signed.Refused -> signed
                is Signed.Done -> Signed.Done(SignedRemoval(plan, signed.value, made.newKeys, pages))
            }
        }
    }

    // ------------------------------------------------------------------ shared

    private fun draft(
        statements: StatementsHeld,
        questions: GiveQuestions,
        target: RemovalTarget,
    ): RemovalDraft = when (target) {
        is RemovalTarget.Revoke -> revokeDraft(statements, questions, statements.statements[target.grant] as Grant)
        is RemovalTarget.PersonRemove -> personRemoveDraft(statements, questions, target.person)
        is RemovalTarget.DeviceCut -> deviceCutDraft(statements, questions, target.device)
    }

    /** The bytes of a statement of [kind] with the basis of [statements] and no id in `prev`. */
    private fun size(
        statements: StatementsHeld,
        kind: KindFields,
    ): Int = writer.size(statements, kind, emptyList())

    /** `true` if the invitee's keys are of the format's lengths and usable. */
    internal fun isUsable(invitee: Invitee): Boolean =
        invitee.signKey.size == SIGN_KEY_SIZE && invitee.sealKey.size == SEALING_KEY_SIZE &&
            invitee.kit.size == KIT_SIZE && invitee.pqSignKey.size == PQ_SIGN_KEY_SIZE &&
            signatures.hasUsableKeys(invitee.signKey, invitee.sealKey)

    /** [signerRefusal] with the account's `genesis` as [sources] hands it. */
    private fun signerRefusal(
        statements: StatementsHeld,
        person: PersonSigner,
        sources: SealingSources,
    ): StatementRefusal? = signerRefusal(statements, person, sources.personStatement(statements.account.host))

    /** [StatementWriter.signerRefusal]: the one check of the signer of every statement the host signs. */
    private fun signerRefusal(
        statements: StatementsHeld,
        person: PersonSigner,
        genesis: ByteArray?,
    ): StatementRefusal? = writer.signerRefusal(statements, person, genesis)

    /**
     * The sealing key of [of], from the bytes of the statement that made them ([StatementWriter.statementOf]):
     * the account's `genesis`, signed with its own key, or a `personAdd` the host's key
     * ([PersonSigner.signKey], checked against the `genesis` before) signed; with usable keys.
     * Null otherwise.
     */
    private fun sealKeyOf(
        of: Id,
        statements: StatementsHeld,
        person: PersonSigner,
        sources: SealingSources,
    ): PublicBytes? {
        val read = writer.statementOf(of, sources.personStatement(of)) ?: return null
        val host = statements.account.host
        val sealKey = when (val kind = read.fields.kind) {
            is GenesisFields -> kind.sealKey.takeIf { of == host && signatures.checkGenesis(read).person }

            is PersonAddFields -> kind.sealKey.takeIf {
                read.by == host && signatures.checkStatement(read, person.publicKey).person
            }

            else -> null
        }
        return sealKey?.takeIf { signatures.hasUsableKeys(read) }
    }

    /** A name record of [name] with 16 random bytes of salt, and the kind [fields] makes of its id. */
    private fun named(
        name: String,
        fields: (Id) -> KindFields,
    ): NamedDraft {
        val (record, id) = names.create(name)
        return NamedDraft(record, id, fields(id))
    }

    private inner class NamedDraft(
        val record: ByteArray,
        val id: Id,
        val fields: KindFields,
    ) {
        fun sign(
            statements: StatementsHeld,
            person: PersonSigner,
        ): Signed<Named> = when (val signed = writer.sign(statements, fields, person)) {
            is Signed.Refused -> signed
            is Signed.Done -> Signed.Done(Named(signed.value, record, id))
        }
    }

    /**
     * The keys part of [plan] with its secrets: each new key's secret drawn, its commitment and
     * id worked out with its `after`; each keybox sealed to its person's key, its keys in the
     * order of their ids, a held key's secret from [secrets], the one copy checked on receipt.
     * Null where a person's sealing key is not known ([sealKeyOf]). A secret drawn here is
     * wiped on every way out but the answer that carries it.
     */
    @Suppress("ReturnCount") // Nothing to seal, or a sealing key not known, returns early.
    private fun seal(
        statements: StatementsHeld,
        plan: KeysPlan,
        person: PersonSigner,
        sources: SealingSources,
        secrets: HeldSecrets,
    ): SealedKeys? {
        if (plan.isEmpty) return SealedKeys(KeysFields.None, emptyList())
        val sealKeys = plan.boxes.associate { it.person to sealKeyOf(it.person, statements, person, sources) }
        if (sealKeys.values.any { it == null }) return null
        val drawn = ArrayList<ByteArray>()
        var sealed: SealedKeys? = null
        try {
            val newKeys = plan.newKeys.map { record ->
                val secret = primitives.crypto.randomBytes(KEY_SIZE).also { drawn += it }
                val commit = keys.commitment(secret)
                val id = keys.keyId(record.collection, commit, plan.afterOf(record.collection))
                Triple(record, commit, NewKey(record.collection, KeySecret(id, secret)))
            }
            val fresh = newKeys.associate { it.first.collection to it.third.key }
            val boxes = plan.boxes.map { box ->
                val boxed = box.keys.map { key ->
                    when (key) {
                        is PlannedKey.New -> fresh.getValue(key.collection)
                        is PlannedKey.Held -> KeySecret(key.key.key, secrets.of(key.key))
                    }
                }
                val sealKey = checkNotNull(sealKeys.getValue(box.person))
                keys.sealKeybox(statements.account.host, box.person, sealKey, boxed.sortedBy { it.id })
            }
            val fields = KeysFields(
                after = plan.after,
                new = newKeys.map { (record, commit, _) -> KeyRecord(record.collection, commit, record.after) },
                boxes = boxes,
            )
            return SealedKeys(fields, newKeys.map { it.third }).also { sealed = it }
        } finally {
            if (sealed == null) drawn.forEach { it.fill(0) }
        }
    }

    private class SealedKeys(
        val fields: KeysFields,
        val newKeys: List<NewKey>,
    ) {
        /**
         * What [sign] gives of [fields]: the new keys' secrets are handed out only in a statement
         * that is signed, and wiped where it is refused or throws.
         */
        inline fun <T> signing(sign: (KeysFields) -> Signed<T>): Signed<T> {
            var done = false
            try {
                return sign(fields).also { done = it is Signed.Done }
            } finally {
                if (!done) newKeys.forEach { it.key.secret.fill(0) }
            }
        }
    }

    /**
     * The writer's own copies of the secrets of held keys: each copied as the caller hands it,
     * kept only if it is 32 bytes and matches its key, and sealed from that copy alone. The
     * caller is asked for each once. [wipe] wipes every copy, on every way out.
     */
    private class HeldSecrets(private val copies: Map<CollectionKey, ByteArray>) {
        /** The keys whose secret checked. */
        val keys: Set<CollectionKey> get() = copies.keys

        operator fun contains(key: CollectionKey): Boolean = key in copies

        /** The copy of [key]'s secret, which must be held. */
        fun of(key: CollectionKey): ByteArray = copies.getValue(key)

        fun wipe() = copies.values.forEach { it.fill(0) }

        companion object {
            val None = HeldSecrets(emptyMap())
        }
    }

    /**
     * The copies of the secrets of [held] the caller hands: each asked for once and copied on
     * receipt; a copy that is not 32 bytes or does not match its key (its commitment, with the
     * key's collection and `after`, gives the key's id, as a record of a `create` or of any
     * other statement) is wiped and left out.
     */
    private fun takeSecrets(
        held: Collection<CollectionKey>,
        keyState: KeyState,
        sources: SealingSources,
    ): HeldSecrets {
        val copies = LinkedHashMap<CollectionKey, ByteArray>()
        // Every copy, from the moment it exists: a check or a caller that throws midway leaves none unwiped.
        val made = ArrayList<ByteArray>()
        var taken = false
        try {
            for (key in held.distinct()) {
                val copy = sources.keySecret(key)?.let(copySecret)?.also { made += it } ?: continue
                val after = keyState.after[key]
                val matches = copy.size == KEY_SIZE && after != null &&
                    keys.matches(copy, key.collection, after, key.key)
                if (matches) copies[key] = copy else copy.fill(0)
            }
            taken = true
        } finally {
            if (!taken) made.forEach { it.fill(0) }
        }
        return HeldSecrets(copies)
    }
}

/**
 * The refusals every kind of [HostStatementWriter] shares: it is signed by an active device of
 * the host, and the account's type has the kind; only `deviceCut` ([inPrivate]) is a private
 * account's too.
 */
fun hostKindRefusal(
    statements: StatementsHeld,
    inPrivate: Boolean,
): StatementRefusal? = hostKindRefusal(statements) ?: StatementRefusal.PrivateAccount.takeIf {
    !inPrivate && statements.account.type == AccountType.Private
}

/**
 * Why a `grant` on [collection] to [to] is not signed: [hostKindRefusal]; [to] is the host, or
 * no `personAdd` the device holds made them; no `create` made [collection]; or the person is
 * removed or the collection deleted, so that it would give nothing once it counts.
 */
fun grantRefusal(
    statements: StatementsHeld,
    collection: Id,
    to: Id,
): StatementRefusal? {
    val state = statements.state
    return hostKindRefusal(statements, inPrivate = false) ?: when {
        to == statements.account.host -> StatementRefusal.IsHost
        statements.statements[to] !is PersonAdd || to !in state.people -> StatementRefusal.NoSuchPerson
        collection !in state.created -> StatementRefusal.NoSuchCollection
        state.people[to] != true || collection !in state.collections -> StatementRefusal.GivesNothing
        else -> null
    }
}

/**
 * Why a removal of [target] is not planned: [hostKindRefusal]; a `revoke` of a grant that is
 * not live; a `personRemove` of the host, or of anyone no `personAdd` the device holds made (a
 * person removed already may be removed again); a `deviceCut` of a device whose `deviceAdd`
 * does not count on the device.
 */
internal fun removalRefusal(
    statements: StatementsHeld,
    target: RemovalTarget,
): StatementRefusal? {
    hostKindRefusal(statements, inPrivate = target is RemovalTarget.DeviceCut)?.let { return it }
    val state = statements.state
    val owner = when (target) {
        is RemovalTarget.PersonRemove -> target.person
        is RemovalTarget.Revoke -> (state.counting[target.grant] as? Grant)?.person
        is RemovalTarget.DeviceCut -> (state.counting[target.device] as? DeviceAdd)?.by
    }
    return if (state.pendingCuts.any { it is PersonRemove && it.person == owner }) {
        StatementRefusal.PendingCut
    } else {
        when (target) {
            is RemovalTarget.Revoke -> StatementRefusal.NoSuchGrant.takeIf {
                state.counting[target.grant] !is Grant || target.grant in state.revoked
            }

            is RemovalTarget.PersonRemove -> when {
                target.person == statements.account.host -> StatementRefusal.IsHost
                statements.statements[target.person] !is PersonAdd -> StatementRefusal.NoSuchPerson
                else -> null
            }

            is RemovalTarget.DeviceCut -> StatementRefusal.NoSuchDevice.takeIf {
                state.counting[target.device] !is DeviceAdd
            }
        }
    }
}

/**
 * The parts of a `rekey` in the order it fits them: of each collection, by id, its new key with
 * the host's keybox for it, one part; then each other reader's keys of it, by person, each key
 * a part of its own, so that a repair is cut at any key.
 */
private fun rekeyUnits(
    plan: KeysPlan,
    host: Id,
): List<Pair<Id, List<PlannedKey>>> {
    val boxes = plan.boxes.sortedWith(compareBy<KeyboxPlan> { it.person != host }.thenBy { it.person })
    val collections = plan.boxes.flatMap { box -> box.keys.map(PlannedKey::collectionId) }.distinct().sorted()
    return collections.flatMap { collection ->
        boxes.flatMap { box ->
            val keys = box.keys.filter { it.collectionId == collection }
            when {
                keys.isEmpty() -> emptyList()
                box.person == host -> listOf(box.person to keys)
                else -> keys.map { box.person to listOf(it) }
            }
        }
    }
}

/** The keys plan of [units], each a person and keys of theirs. */
private fun rekeyPlan(
    statements: StatementsHeld,
    units: List<Pair<Id, List<PlannedKey>>>,
): KeysPlan {
    val boxes = units.groupBy({ it.first }, { it.second }).mapValues { (_, keys) -> keys.flatten() }
    val fresh = boxes.values.flatten().filterIsInstance<PlannedKey.New>().map { it.collection }
    return keysPlan(statements, fresh, boxes)
}
