package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.createAfter
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges the writer's rules of a trace's `write` and `sign` events by the
 * module's writer, from what the device held right before the event and the event's intent.
 *
 * A `write` of an honest device: the plan worked out again must give the entry's `dev`, its
 * key, `prev` and `replaces`, but where `given` says the caller set one. One that wrote nothing
 * must be refused by the plan: for the place it names, or with no place named, for some place
 * the device could have drawn. A `sign` of an honest device: `by`, the signature, `n` and
 * `prev`, the device's signature of a `deviceAdd`, and the keys of a host's `create`; the keys
 * of `grant`, `revoke`, `personRemove` and a `rekey` the app password makes, cut-offs and
 * `last` by [HostStatementJudge].
 */
class WriterJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    private val hosts = HostStatementJudge(world, tally, fail)

    /**
     * Judges the write of [header] by [device] from what it held before; gives the chain the plan
     * writes in, null for a modified app's entry.
     */
    fun write(
        device: ReplayedDevice,
        header: EntryHeader,
        honest: Boolean,
        given: Set<String>,
    ): ChainId? {
        if (!honest) {
            tally.applied("write: a modified app's entry")
            return null
        }
        val place = placeOf(header.auth, device) ?: fail("an honest write under ${header.auth}, which is no place")
        val plan = plan(device, place, header.change.item, header.change.set + header.change.deleted)
        val change = (plan as? WritePlan.Planned)?.change
            ?: fail("the plan refuses (${(plan as WritePlan.Refused).reason}) what the model wrote")
        same("auth", change.auth, header.auth)
        same("dev", change.device, header.device)
        same("sig", true, header.signed)
        if ("key" !in given) same("key (gen)", change.key, header.key)
        if ("replaces" !in given) same("replaces", change.replaces, header.change.replaces)
        if ("prev" !in given) same("prev", change.prev, header.prev)
        tally.judged("write: the plan (dev, key, prev, replaces)")
        return change.chain
    }

    /** A write that made nothing: the plan refuses the place named, or some place the device could draw. */
    fun nothingWritten(
        device: ReplayedDevice,
        auth: Id?,
    ) {
        if (auth != null) {
            val place = placeOf(auth, device) ?: fail("no write under $auth, which is no place")
            val plan = plan(device, place, PLACEHOLDER_ITEM, setOf(PLACEHOLDER_PATH))
            if (plan is WritePlan.Planned) fail("the plan writes where the model wrote nothing")
            tally.judged("write, none made, its place named: refused (${(plan as WritePlan.Refused).reason})")
            return
        }
        val places = placesToDraw(device)
        val refused = places.count { place ->
            plan(device, place, PLACEHOLDER_ITEM, setOf(PLACEHOLDER_PATH)) is WritePlan.Refused
        }
        when {
            places.isEmpty() -> tally.judged("write, none made, no place named: none to draw")
            refused == places.size -> tally.judged("write, none made, no place named: every place refused")
            refused > 0 -> tally.judged("write, none made, no place named: one of several places refused")
            else -> fail("the plan writes at every place the device could draw, and the model wrote nothing")
        }
    }

    /** Judges a statement just before its signer takes it, from what the signer holds then. */
    fun sign(event: JsonObject) {
        val rules = event["rules"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        val id = event.id("id")
        val statement = world.statements[id]
        val base = statement?.base ?: world.future.getValue(id)
        val device = world.device(event.int("d"))
        val kind = event.string("kind")
        if (rules.isEmpty()) {
            tally.applied("sign $kind: a modified app's, only judged when offered")
            return
        }
        val held = StatementsHeld.of(device.holdings)
        val basis = statementBasis(held)
        same("by", basis.by, base.by)
        same("sig", true, base.personSigned)
        same("n", basis.n, base.n)
        same("prev", basis.prev.toSet(), base.prev)
        if ("cosig" in rules) {
            same("cosig", true, (statement as DeviceAdd).deviceSigned)
        }
        tally.judged("sign $kind: by, sig, n, prev" + if ("cosig" in rules) ", cosig" else "")
        if (statement == null) return
        if ("keys" in rules && statement is Create) judgeCreateKeys(held, statement)
        hosts.judge(event, device, statement, rules)
    }

    /**
     * A host's `create`: one key, of its own collection, with the `after` the writer gives,
     * sealed to the host alone.
     */
    private fun judgeCreateKeys(
        held: StatementsHeld,
        create: Create,
    ) {
        val declaration = create.keys.declarations.singleOrNull() ?: fail("a create that declares not one key")
        same("create: the key's collection", create.id, declaration.collection)
        same("create: the key's after", createAfter(held).toSet(), declaration.after)
        same("create: the keyboxes", listOf(Keybox(held.account.host, setOf(declaration.key))), create.keys.boxes)
        tally.judged("sign create: keys")
    }

    private fun plan(
        device: ReplayedDevice,
        place: WritePlace,
        item: Id,
        paths: Set<FieldPath>,
    ): WritePlan {
        val verdicts = device.answers.headers
        val facts = device.holdings.headers.keys.associateWith { id ->
            verdicts.verdicts[id]
                ?.let { HeaderFacts(readable = true, whole = id in verdicts.whole, verdict = it) }
                ?: HeaderFacts.Unread
        }
        val questions = MemoryQuestions(device.holdings, facts)
        val sorted = paths.sortedBy { it.value }
        val request = ChangeRequest(place, item, time = 0uL, set = sorted, deleted = emptyList())
        return planChange(questions, request) { chain ->
            device.chainEnds[chain.auth.toString()]?.let(::traceId)
        }
    }

    /** The place an `auth` names: a `create`'s collection, a grant's, or a person's private part. */
    private fun placeOf(
        auth: Id,
        device: ReplayedDevice,
    ): WritePlace? = when (val statement = world.statements[auth]) {
        is Create -> WritePlace.Collection(auth)
        is Grant -> WritePlace.Collection(statement.collection, grant = auth)
        is Genesis, is PersonAdd -> WritePlace.PrivatePart.takeIf { auth == device.holdings.person }
        else -> null
    }

    /** What the model's writer draws among with no place named (`gen.Sim.auths`), by the device's own state. */
    private fun placesToDraw(device: ReplayedDevice): List<WritePlace> {
        val holdings = device.holdings
        val state = AccountState.of(holdings)
        return when {
            !state.isActive(holdings.device) -> emptyList()

            holdings.person == holdings.host -> state.collections.sorted().map { WritePlace.Collection(it) }

            else -> state.countingOf<Grant>()
                .filter { it.person == holdings.person && it.level == GrantLevel.Edit }
                .filter { it.id !in state.revoked && it.collection in state.collections }
                .sortedBy { it.id }
                .map { WritePlace.Collection(it.collection, grant = it.id) }
        }
    }

    private fun <T> same(
        what: String,
        computed: T,
        expected: T,
    ) {
        if (computed != expected) fail("$what: computed $computed, expected $expected")
    }

    private companion object {
        val PLACEHOLDER_ITEM = traceId("00000000")
        val PLACEHOLDER_PATH = FieldPath("a")
    }
}
