package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

/**
 * Judges [statement] by the statements the device holds.
 * A guest's statement waits while the device lacks their `personAdd`: only a statement the
 * device holds shows who its signer is. [StatementAnswer.Have] and [StatementAnswer.Keep]
 * describe storage decisions made outside these rules.
 */
fun judgeStatement(
    statement: Statement,
    holdings: Holdings,
): StatementAnswer = judgeStatement(statement, holdings.account, holdings.statements) {
    RemovalLists(holdings.statements.values, holdings.host).voids(it)
}

/**
 * [judgeStatement] by the statements [held] of [account], with rule 4 as [voids] gives it: one
 * that keeps a table it adds to answers it without reading every statement again.
 */
internal fun judgeStatement(
    statement: Statement,
    account: Account,
    held: Map<Id, Statement>,
    voids: (Statement) -> Boolean,
): StatementAnswer {
    val host = account.host
    return when {
        account.type == AccountType.Private && isRefusedInPrivateAccount(statement) ->
            StatementAnswer.Refuse

        statement is Genesis -> {
            val made = statement.id == host && statement.by == host && statement.personSigned
            if (made) StatementAnswer.Take else StatementAnswer.Refuse
        }

        isSignedByHost(statement) -> judgeHostStatement(statement, host)

        // Until we have the guest's key the signature is unchecked. Retry from
        // the original bytes when personAdd arrives, just as for a single batch.
        account.type == AccountType.Shareable && statement.by !in held &&
            (statement is DeviceAdd || statement is DeviceRemove) -> StatementAnswer.Wait

        else -> judgeGuestStatement(statement, held, voids)
    }
}

/**
 * A statement is void if a `personRemove` names its signer, unless the `last` of every such
 * `personRemove` lists it. `last` lists `deviceAdd` statements and nothing else, and nobody
 * removes the host.
 */
class RemovalLists(
    held: Collection<Statement>,
    private val host: Id,
) {
    private val lasts = HashMap<Id, Set<Id>>()
    private val pending = mutableSetOf<Id>()

    init {
        val byId by lazy(LazyThreadSafetyMode.NONE) { held.associateBy { it.id } }
        for (statement in held) {
            if (statement is PersonRemove) {
                add(if (statement.pages == null) statement else statement.resolved(byId) as PersonRemove)
            }
        }
    }

    /** Narrows the ids listed by every removal of this person. Returns the number of ids visited. */
    internal fun add(removal: PersonRemove): Int {
        if (removal.pages != null) {
            pending += removal.person
            return 0
        }
        val last = removal.last
        val before = lasts[removal.person]
        return if (before == null) {
            lasts[removal.person] = last
            last.size
        } else {
            val (small, large) = if (before.size <= last.size) before to last else last to before
            lasts[removal.person] = small.filterTo(HashSet()) { it in large }
            small.size
        }
    }

    /** `true` if [statement] is void by rule 4. */
    fun voids(statement: Statement): Boolean {
        val last = lasts[statement.by] ?: return statement.by in pending && statement !is DeviceAdd
        return statement.by != host && !(statement is DeviceAdd && statement.id in last)
    }
}

/** Rule 1: the kinds a private account does not have, whoever signs them. */
private fun isRefusedInPrivateAccount(statement: Statement): Boolean = when (statement) {
    is CutPage -> statement.scope != CutScope.Device

    is PersonAdd, is PersonRemove, is Rename, is Grant, is Revoke, is Rekey -> true

    is Genesis, is Settings, is Create, is Purge, is CollectionDelete,
    is DeviceAdd, is DeviceRemove, is DeviceCut,
    -> false
}

/** The kinds only the host's key signs. */
private fun isSignedByHost(statement: Statement): Boolean = when (statement) {
    is Settings, is PersonAdd, is PersonRemove, is Rename, is Create, is Grant,
    is Revoke, is Rekey, is Purge, is CollectionDelete, is DeviceCut, is CutPage,
    -> true

    is Genesis, is DeviceAdd, is DeviceRemove -> false
}

/** Rules 2 and 3 for a kind of the host's. */
private fun judgeHostStatement(
    statement: Statement,
    host: Id,
): StatementAnswer {
    val signed = statement.by == host && statement.personSigned
    val removesHost = statement is PersonRemove && statement.person == host
    return if (signed && !removesHost) StatementAnswer.Take else StatementAnswer.Refuse
}

/**
 * Rules 1, 2 and 4 for a statement about a person's own devices: a `deviceAdd`, signed by
 * the person and by the new device, or a `deviceRemove`, signed by the person. Any other kind
 * that is not the host's is one the build does not know.
 */
private fun judgeGuestStatement(
    statement: Statement,
    held: Map<Id, Statement>,
    voids: (Statement) -> Boolean,
): StatementAnswer {
    val signer = held[statement.by]
    return when {
        !isSignedAsDeviceStatement(statement) -> StatementAnswer.Refuse
        signer !is PersonAdd && signer !is Genesis -> StatementAnswer.Refuse
        voids(statement) -> StatementAnswer.Void
        else -> StatementAnswer.Take
    }
}

private fun isSignedAsDeviceStatement(statement: Statement): Boolean = when (statement) {
    is DeviceAdd -> statement.personSigned && statement.deviceSigned

    is DeviceRemove -> statement.personSigned

    is Genesis, is Settings, is PersonAdd, is PersonRemove, is Rename, is Create, is Grant,
    is Revoke, is Rekey, is Purge, is CollectionDelete, is DeviceCut, is CutPage,
    -> false
}
