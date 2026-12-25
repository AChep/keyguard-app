package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesCutOffs
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.CutLevel
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.KeysPlan
import com.artemchep.keyguard.feature.nativeaccount.write.Leaving
import com.artemchep.keyguard.feature.nativeaccount.write.PlannedKey
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalDraft
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalPlan
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.deviceCutDraft
import com.artemchep.keyguard.feature.nativeaccount.write.grantRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.hostKindRefusal
import com.artemchep.keyguard.feature.nativeaccount.write.personRemoveDraft
import com.artemchep.keyguard.feature.nativeaccount.write.plan
import com.artemchep.keyguard.feature.nativeaccount.write.planRekey
import com.artemchep.keyguard.feature.nativeaccount.write.revokeDraft
import com.artemchep.keyguard.feature.nativeaccount.write.sealableKeys
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Judges what the rules fix of a host statement an honest device signs (`sign` events with
 * `keys`, `keycare`, `cuts` and `last`) by the module's host writer, from what the device held
 * right before the event and what the event was given: `overflow` and `defer` of its `intent`
 * are taken as given, since the model does not size a statement.
 *
 * A removal is planned and signed as a caller has it done, through [HostStatementWriter.remove]
 * (its `intent` forced as given), on the device's holdings with every id padded to 32 bytes
 * ([PaddedSigning]); the statement it signs is read back and compared with the one the model
 * signed: `n` and `prev`; the keys declared, by collection and `after`; the keyboxes, by person
 * and which keys each holds; `last`; the cut-offs, chain by chain and entry by entry.
 *
 * If the writer refuses what the model signs, check the reason against the device's state.
 * Compare the unsigned draft in that case.
 */
@Suppress("TooManyFunctions") // One function for each kind, and one for each comparison they share.
class HostStatementJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    private val signing = PaddedSigning()
    private val writer = HostStatementWriter(signing.primitives)

    /** Judges [statement], signed by [device] with the rules [rules] of [event]. */
    fun judge(
        event: JsonObject,
        device: ReplayedDevice,
        statement: Statement,
        rules: Set<String>,
    ) {
        val held = StatementsHeld.of(device.holdings)
        val kind = event.string("kind")
        when (statement) {
            is Grant -> if ("keys" in rules) grant(held, statement)

            is Rekey -> if ("keycare" in rules) rekey(held, statement)

            is CarriesCutOffs -> removal(event, device, held, statement, rules)

            else -> if (kind == "personAdd" || kind == "rename") {
                val refusal = hostKindRefusal(held, inPrivate = false)
                refused(kind, refusal, signerRefusal(held, inPrivate = false))
                if (refusal == null) tally.judged("sign $kind: the writer signs it too (hostKindRefusal)")
            }
        }
    }

    private fun grant(
        held: StatementsHeld,
        grant: Grant,
    ) {
        val holdings = held.asHoldings
        val state = AccountState.of(holdings)
        val expected = signerRefusal(held, inPrivate = false) ?: when {
            grant.person == held.account.host -> StatementRefusal.IsHost

            held.statements[grant.person] !is PersonAdd || grant.person !in state.people ->
                StatementRefusal.NoSuchPerson

            grant.collection !in state.created -> StatementRefusal.NoSuchCollection

            state.people[grant.person] != true || grant.collection !in state.collections ->
                StatementRefusal.GivesNothing

            else -> null
        }
        refused("grant", grantRefusal(held, grant.collection, grant.person), expected)
        val access = grant.person != held.account.host && state.people[grant.person] == true &&
            grant.collection in state.collections
        val keyState = KeyState.of(holdings, state)
        val keys = if (access) sealableKeys(held, keyState, grant.collection, grant.person) else emptyList()
        val boxes = if (keys.isEmpty()) emptyMap() else mapOf(grant.person to keys.map { "held ${it.key}" }.toSet())
        same("grant: keys declared", emptySet<Pair<Id, Set<Id>>>(), declared(grant.keys))
        same("grant: keyboxes", boxes, boxes(grant.keys))
        tally.judged("sign grant: keys, by sealableKeys (the sealing rule)")
    }

    private fun rekey(
        held: StatementsHeld,
        rekey: Rekey,
    ) {
        refused("rekey", hostKindRefusal(held, inPrivate = false), signerRefusal(held, inPrivate = false))
        val plan = planRekey(held, KeyState.of(held.asHoldings, AccountState.of(held.asHoldings)).held)
        if (plan.isEmpty) fail("rekey: the writer has nothing to do where the model signs one")
        sameKeys("rekey", plan, rekey.keys)
        tally.judged("sign rekey: keycare, by planRekey")
    }

    private fun removal(
        event: JsonObject,
        device: ReplayedDevice,
        held: StatementsHeld,
        statement: CarriesCutOffs,
        rules: Set<String>,
    ) {
        val kind = event.string("kind")
        if (statement is Revoke && held.statements[statement.grant] !is Grant) {
            tally.judged("sign revoke: of a grant the signer does not hold, read off the world (place 7)")
        }
        val intent = event["intent"]?.jsonObject
        val leaving = Leaving(
            otherKeyboxes = intent?.get("defer")?.jsonPrimitive?.boolean == true,
            declarations = intent?.get("overflow")?.jsonArray
                ?.map { traceId(it.jsonPrimitive.content) }
                ?.toSet()
                .orEmpty(),
            cutLevel = CutLevel.Default,
        )
        val given = if (intent.isNullOrEmpty()) "" else " (intent ${intent.keys.sorted().joinToString()} as given)"
        val forced = if (intent.isNullOrEmpty()) null else leaving
        val made = signed(kind, device, held, statement, forced)
        if (made != null) {
            compareSigned(kind, statement, made, rules, given)
        } else {
            // Nothing signed: its draft of what the model signed, the grant read off the world if need be.
            compareDraft(kind, statement, draft(held, device, statement).plan(leaving) { 0 }, rules, given)
        }
    }

    /**
     * [statement] planned and signed by the writer as a caller has it done, on the device's
     * holdings padded, [forced] as the model's `intent` gave it; read back. Null where it is
     * refused, for the reason the case has.
     */
    private fun signed(
        kind: String,
        device: ReplayedDevice,
        held: StatementsHeld,
        statement: CarriesCutOffs,
        forced: Leaving?,
    ): CarriesCutOffs? {
        val target = when (statement) {
            is Revoke -> RemovalTarget.Revoke(statement.grant)
            is PersonRemove -> RemovalTarget.PersonRemove(statement.person)
            is DeviceCut -> RemovalTarget.DeviceCut(statement.device)
        }
        val facts = MemoryGiveQuestions.factsOf(device.holdings, device.answers)
        val padded = device.holdings.padded()
        val questions = MemoryGiveQuestions(padded, facts.paddedFacts())
        val leaving = forced?.let { it.copy(declarations = it.declarations.mapTo(HashSet()) { id -> id.padded() }) }
        val sources = signing.sources(padded)
        return when (val signed = writer.remove(questions, target.padded(), signing.signer, sources, leaving)) {
            is Signed.Done -> signed.value.statement.statement as CarriesCutOffs

            is Signed.Refused -> {
                refused(kind, signed.reason, expectedRefusal(held, statement))
                null
            }
        }
    }

    /** The statement the writer signed, [made], against the one the model signed, its ids padded. */
    private fun compareSigned(
        kind: String,
        statement: CarriesCutOffs,
        made: CarriesCutOffs,
        rules: Set<String>,
        given: String,
    ) {
        same("$kind: n", statement.base.n, made.base.n)
        same("$kind: prev", statement.base.prev.padded(), made.base.prev)
        tally.judged("sign $kind: signed through HostStatementWriter.remove, read back$given")
        if ("keys" in rules && statement !is DeviceCut) {
            val model = (statement as? Revoke)?.keys ?: (statement as PersonRemove).keys
            sameParts(kind, model.padded(), (made as? Revoke)?.keys ?: (made as PersonRemove).keys)
            tally.judged("sign $kind: keys, by the writer's plan$given")
        }
        if ("cuts" in rules) {
            same("$kind: cut-offs", statement.cuts.padded(), made.cuts)
            tally.judged("sign $kind: cuts, by the writer's plan")
        }
        if ("last" in rules) {
            same("$kind: last", (made as PersonRemove).last, (statement as PersonRemove).last.padded())
            tally.judged("sign $kind: last, by the writer's plan")
        }
    }

    /** The writer's draft of [statement], [plan], where it refuses to sign it, against the one the model signed. */
    private fun compareDraft(
        kind: String,
        statement: CarriesCutOffs,
        plan: RemovalPlan,
        rules: Set<String>,
        given: String,
    ) {
        if ("keys" in rules && statement !is DeviceCut) {
            sameKeys(kind, plan.keys, (statement as? Revoke)?.keys ?: (statement as PersonRemove).keys)
            tally.judged("sign $kind: keys, by the writer's plan$given")
        }
        if ("cuts" in rules) {
            sameCuts(kind, plan, statement)
            tally.judged("sign $kind: cuts, by the writer's plan")
        }
        if ("last" in rules) {
            same("$kind: last", plan.last.toSet(), (statement as PersonRemove).last)
            tally.judged("sign $kind: last, by the writer's plan")
        }
    }

    /** The draft of [statement] the writer makes on the device's holdings as they are, with the trace's ids. */
    private fun draft(
        held: StatementsHeld,
        device: ReplayedDevice,
        statement: CarriesCutOffs,
    ): RemovalDraft {
        val facts = MemoryGiveQuestions.factsOf(device.holdings, device.answers)
        val questions = MemoryGiveQuestions(device.holdings, facts)
        return when (statement) {
            is Revoke -> {
                val grant = held.statements[statement.grant] as? Grant
                revokeDraft(held, questions, grant ?: world.statements.getValue(statement.grant) as Grant)
            }

            is PersonRemove -> personRemoveDraft(held, questions, statement.person)

            is DeviceCut -> deviceCutDraft(held, questions, statement.device)
        }
    }

    /**
     * Why the writer must refuse [statement] on a device that holds [held], by the case alone:
     * the device is no active device of the host; a `revoke` of a grant the device does not
     * hold, or that is revoked there; a `personRemove` of someone whose `personAdd` it does not
     * hold; a `deviceCut` of a device whose `deviceAdd` does not count there. Null where it
     * must sign.
     */
    private fun expectedRefusal(
        held: StatementsHeld,
        statement: CarriesCutOffs,
    ): StatementRefusal? {
        val state = AccountState.of(held.asHoldings)
        return signerRefusal(held, inPrivate = statement is DeviceCut) ?: when {
            statement is Revoke && (held.statements[statement.grant] !is Grant || statement.grant in state.revoked) ->
                StatementRefusal.NoSuchGrant

            statement is PersonRemove && held.statements[statement.person] !is PersonAdd ->
                StatementRefusal.NoSuchPerson

            statement is DeviceCut && state.counting[statement.device] !is DeviceAdd -> StatementRefusal.NoSuchDevice

            else -> null
        }
    }

    /** The keys the model signed, padded, against those the writer signed: by collection and `after`, and by keybox. */
    private fun sameParts(
        what: String,
        model: KeysPart,
        made: KeysPart,
    ) {
        same("$what: keys declared (collection, after)", declared(model), declared(made))
        same("$what: keyboxes (person, keys)", boxes(model), boxes(made))
    }

    private fun sameKeys(
        what: String,
        plan: KeysPlan,
        model: KeysPart,
    ) {
        val computed = plan.newKeys.map { it.collection to plan.afterOf(it.collection) }.toSet()
        same("$what: keys declared (collection, after)", computed, declared(model))
        val planned = plan.boxes.associate { box ->
            box.person to box.keys.map { key ->
                when (key) {
                    is PlannedKey.New -> "new ${key.collection}"
                    is PlannedKey.Held -> "held ${key.key.key}"
                }
            }.toSet()
        }
        same("$what: keyboxes (person, keys)", planned, boxes(model))
    }

    private fun sameCuts(
        what: String,
        plan: RemovalPlan,
        model: CarriesCutOffs,
    ) {
        val computed = plan.cuts.associate { it.chain to listOf(it.entries.toSet()) }
        same("$what: cut-offs", computed, model.cuts)
    }

    /** The keys [keys] declares, by collection and `after`. */
    private fun declared(keys: KeysPart): Set<Pair<Id, Set<Id>>> =
        keys.declarations.map { it.collection to it.after }.toSet()

    /** The keyboxes of [keys] by person: a key it declares as "new" and its collection, any other as "held". */
    private fun boxes(keys: KeysPart): Map<Id, Set<String>> {
        val fresh = keys.declarations.associate { it.key to it.collection }
        return keys.boxes.associate { box ->
            box.person to box.keys.map { key -> fresh[key]?.let { "new $it" } ?: "held $key" }.toSet()
        }
    }

    /**
     * Why the device of [held] signs none of the host's kinds, by its state alone: it is not an
     * active device of the host, or the account is private and the kind not [inPrivate].
     */
    private fun signerRefusal(
        held: StatementsHeld,
        inPrivate: Boolean,
    ): StatementRefusal? {
        val state = AccountState.of(held.asHoldings)
        val host = held.account.host
        return when {
            held.device == null -> StatementRefusal.NotEnrolled
            !state.isActive(held.device) -> StatementRefusal.Stopped
            held.person != host || !state.isActiveDeviceOf(held.device, host) -> StatementRefusal.NotHost
            !inPrivate && held.account.type == AccountType.Private -> StatementRefusal.PrivateAccount
            else -> null
        }
    }

    /**
     * A refusal of the writer where the model signs, [refusal], must be [expected], the reason
     * the case has by the device's state; it is counted by kind and reason, a finding to report.
     */
    private fun refused(
        kind: String,
        refusal: StatementRefusal?,
        expected: StatementRefusal?,
    ) {
        same("$kind: the writer's refusal", refusal, expected)
        if (refusal != null) tally.judged("sign $kind: the writer refuses ($refusal) where the model signs")
    }

    private fun <T> same(
        what: String,
        computed: T,
        expected: T,
    ) {
        if (computed != expected) fail("$what: computed $computed, expected $expected")
    }
}
