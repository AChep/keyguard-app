package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.RenameFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.personKeys
import com.artemchep.keyguard.feature.nativeaccount.model.Id

// Name records and recovery boxes travel beside statements under bundle keys 10 and 11.

/** What a device answers to a name record or a recovery box a peer handed it. */
enum class RecordAnswer {
    /** The app stores it. */
    Keep,

    /** It holds this name record, or a box of that person, already: nothing is stored. */
    Have,

    /** It does not read, no statement the device holds names it, or its signature does not check. */
    Refuse,

    /**
     * It is well formed and this build cannot read it: a recovery box of a
     * later format, or a name record or a box with a field this build does not know that is
     * needed. It is not stored and not refused, and counts against nobody: it stays with its
     * giver.
     */
    Waits,
}

/**
 * The answer to one name record.
 *
 * @property id its id, `H("name", its bytes)`; null where it does not read.
 * @property person the person a statement the device holds names it for; null where none does.
 */
class NameTaken(
    val bytes: PublicBytes,
    val id: Id?,
    val person: Id?,
    val answer: RecordAnswer,
)

/**
 * The answer to one recovery box.
 *
 * @property person the person it is of, as it says in the clear; null where it does not read.
 */
class BoxTaken(
    val bytes: PublicBytes,
    val person: Id?,
    val answer: RecordAnswer,
)

/**
 * Takes the name records and recovery boxes of a bundle, judged by the statements the device
 * holds, as their objects: what the app read.
 */
class TakeRecords(primitives: Primitives) {
    private val names = NameRecords(primitives)
    private val kit = RecoveryKit(primitives)
    private val signatures = Signatures(primitives)

    /**
     * Each of [records]: kept where a statement of [statements] (a `genesis`, a `personAdd`
     * or a `rename`) names its id and the device does not hold it ([held]); refused where none
     * does or it does not read.
     */
    fun names(
        records: List<PublicBytes>,
        statements: Collection<StatementObject>,
        held: (Id) -> Boolean,
    ): List<NameTaken> {
        val named = LinkedHashMap<Id, Id>()
        statements.forEach { statement ->
            when (val kind = statement.fields.kind) {
                is GenesisFields -> named.getOrPut(kind.name) { statement.id }
                is PersonAddFields -> named.getOrPut(kind.name) { statement.id }
                is RenameFields -> named.getOrPut(kind.name) { kind.person }
                else -> Unit
            }
        }
        val kept = HashSet<Id>()
        return records.map { bytes ->
            val read = names.read(bytes.toByteArray())
            val record = (read as? Read.Ok)?.value
            val person = record?.id?.let(named::get)
            val answer = when {
                read == Read.Waits -> RecordAnswer.Waits
                record == null || person == null -> RecordAnswer.Refuse
                held(record.id) || !kept.add(record.id) -> RecordAnswer.Have
                else -> RecordAnswer.Keep
            }
            NameTaken(bytes, record?.id, person, answer)
        }
    }

    /**
     * Each of [boxes] of the account [acct]: kept where it reads, is of [acct], its person's
     * `genesis` or `personAdd` is among [statements], and `sig` is valid under that statement's
     * `signKey`; and the device keeps none for that person
     * yet ([kept]): the first that checks, for each person. Refused otherwise.
     */
    fun boxes(
        boxes: List<PublicBytes>,
        acct: Id,
        statements: Collection<StatementObject>,
        kept: (Id) -> Boolean,
    ): List<BoxTaken> {
        val makers = statements.associateBy { it.id }
        val now = HashSet<Id>()
        return boxes.map { bytes ->
            val read = kit.readBox(bytes.toByteArray())
            val box = (read as? Read.Ok)?.value
            val person = box?.fields?.person
            val keys = person?.let(makers::get)?.takeIf { it.accountId == acct }?.personKeys()
            val checks = box != null && box.fields.acct == acct && keys != null &&
                signatures.checkRecoveryBox(box, keys.publicKey)
            val answer = when {
                read == Read.Waits -> RecordAnswer.Waits
                !checks -> RecordAnswer.Refuse
                kept(person) || !now.add(person) -> RecordAnswer.Have
                else -> RecordAnswer.Keep
            }
            BoxTaken(bytes, person, answer)
        }
    }
}
