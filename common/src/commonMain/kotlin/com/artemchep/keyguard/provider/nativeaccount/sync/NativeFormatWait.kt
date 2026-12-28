package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.account.AccountFormats
import com.artemchep.keyguard.feature.nativeaccount.account.FormatAdmission
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.formatOf
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** Only identifiers survive a wait. The giver or queue retains the original bytes. */
data class NativeFormatWait(
    val minimum: ULong? = null,
    val statements: Map<Id, ULong> = emptyMap(),
) {
    override fun toString(): String = "NativeFormatWait($minimum, ${statements.size} statements)"
}

internal class Admitted(
    val bundle: NativeReadBundle,
    val wait: NativeFormatWait,
)

/** Run inside the taking transaction, before charging intake or retaining any dependency.
 * A statement cannot authorize its own format. Reconsider newer units on the post-commit wake.
 */
internal fun NativeReadBundle.admit(
    minimum: ULong,
    formats: AccountFormats = AccountFormats.Current,
): Admitted = if (minimum >= formats.readable.last()) Admitted(this, NativeFormatWait()) else classify(minimum, formats)

private fun NativeReadBundle.classify(
    minimum: ULong,
    formats: AccountFormats,
): Admitted {
    val check = MinimumCheck(minimum, formats)
    val admittedStatements = statements.filter(check::statement)
    val admittedRows = rows.filter { row ->
        check.eligible(row.header.id, row.header.format) && check.statement(row.deviceAdd) &&
            row.named.all { check.eligible(it.header.id, it.header.format) && check.statement(it.deviceAdd) }
    }
    // Boxes have no id. Keep the containing item for the same retry as a future statement.
    var required = check.deferred.values.minOrNull()
    val admittedBoxes = boxes.filter { bytes ->
        val version = formatOf(bytes.toByteArray())
        val later = version?.let { formats.admission(it, minimum) } as? FormatAdmission.AfterMinimum
        if (later != null) required = minOf(required ?: later.required, later.required)
        later == null
    }
    if (required == null) return Admitted(this, NativeFormatWait())
    val accepted = NativeReadBundle(
        removals = removals,
        statements = admittedStatements,
        rows = admittedRows,
        payloads = payloads,
        unreadable = unreadable,
        names = names,
        // A deferred statement may be the one that authorizes the image. Retry them together.
        icons = if (admittedStatements.size == statements.size) icons else emptyList(),
        boxes = admittedBoxes,
        ends = ends,
        unreadableBytes = unreadableBytes,
        waiting = waiting + check.deferred.keys,
        waitingStatements = waitingStatements,
        malformedStatements = malformedStatements,
    )
    return Admitted(accepted, NativeFormatWait(required, check.changes))
}

private class MinimumCheck(
    private val minimum: ULong,
    private val formats: AccountFormats,
) {
    val deferred = mutableMapOf<Id, ULong>()
    val changes = mutableMapOf<Id, ULong>()

    fun eligible(
        id: Id,
        version: ULong,
    ): Boolean = when (val result = formats.admission(version, minimum)) {
        FormatAdmission.Eligible -> true

        FormatAdmission.NewReader -> error("A codec returned an unregistered format")

        is FormatAdmission.AfterMinimum -> {
            deferred[id] = result.required
            false
        }
    }

    fun statement(value: StatementObject?): Boolean {
        if (value == null || eligible(value.id, value.format)) return true
        changes[value.id] = value.format
        return false
    }
}

/** Under the fetcher's lock. Missing minimum means the app needs another reader.
 * Check the committed minimum when scheduling the next round, including waits from an
 * earlier round that finished after another slot or a session changed the account.
 */
internal class NativeMailboxWaits {
    private class Wait(
        val accountId: String,
        val giver: Id,
        val minimum: ULong?,
    )

    private val items = LinkedHashMap<String, Wait>()

    fun remember(
        key: String,
        accountId: String,
        giver: Id,
        minimum: ULong?,
    ) {
        items[key] = Wait(accountId, giver, minimum)
        if (items.size > NATIVE_FETCH_SKIPPED_LIMIT) items.remove(items.keys.first())
    }

    operator fun contains(key: String): Boolean = key in items

    fun release(
        accountId: String,
        minimum: ULong,
        scheduled: Set<Id> = emptySet(),
        room: Int = NATIVE_FETCH_RETRY_MOST,
    ): Set<Id> {
        if (minimum <= 1uL) return emptySet()
        val ready = linkedSetOf<Id>()
        items.entries.removeAll { (_, wait) ->
            when {
                wait.accountId != accountId || wait.minimum == null || wait.minimum > minimum -> false
                wait.giver in scheduled || wait.giver in ready -> true
                ready.size >= room -> false
                else -> ready.add(wait.giver)
            }
        }
        return ready
    }
}
