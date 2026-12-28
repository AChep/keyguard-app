package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.CutOff
import com.artemchep.keyguard.feature.nativeaccount.codec.CutPageFields
import com.artemchep.keyguard.feature.nativeaccount.model.CutScope
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

internal const val CUT_PAGE_LIMIT = 192 * 1024

// One predecessor, common fields, target, list lengths and the 3,373-byte signature.
// The writer checks the final encoded size independently before signing.
private const val PAGE_PAYLOAD = CUT_PAGE_LIMIT - 4096
private const val ENCODED_ID = 34
private const val FRAGMENT_PREFIX = 1 + 3 + 2 * ENCODED_ID + 3

/** Split even one many-ended chain. The actual preceding page ID is filled in at signing. */
internal fun RemovalPlan.cutPages(): List<CutPageFields> {
    val (scope, id) = when (val of = target) {
        is RemovalTarget.PersonRemove -> CutScope.Person to of.person
        is RemovalTarget.Revoke -> CutScope.Grant to of.grant
        is RemovalTarget.DeviceCut -> CutScope.Device to of.device
    }
    val result = mutableListOf<CutPageFields>()
    var devices = mutableListOf<Id>()
    var fragments = mutableListOf<CutOff>()
    var space = PAGE_PAYLOAD
    fun flush() {
        if (devices.isEmpty() && fragments.isEmpty()) return
        result += CutPageFields(scope, id, result.size.toULong(), null, devices, fragments)
        devices = mutableListOf()
        fragments = mutableListOf()
        space = PAGE_PAYLOAD
    }
    for (device in last) {
        if (space < ENCODED_ID) flush()
        devices += device
        space -= ENCODED_ID
    }
    for (cut in cuts) {
        var offset = 0
        while (offset < cut.ends.size) {
            if (space < FRAGMENT_PREFIX + ENCODED_ID) flush()
            val count = minOf((space - FRAGMENT_PREFIX) / ENCODED_ID, cut.ends.size - offset)
            val part = cut.ends.subList(offset, offset + count)
            fragments += CutOff(cut.chain.device, cut.chain.auth, part)
            space -= FRAGMENT_PREFIX + count * ENCODED_ID
            offset += count
        }
    }
    flush()
    return result
}

/** Each preceding cut page occupies one statement number. */
internal fun StatementBasis.afterPages(count: ULong): StatementBasis = copy(n = n + count)

internal fun StatementWriter.signPages(
    statements: StatementsHeld,
    plan: RemovalPlan,
    person: PersonSigner,
): Signed<List<FinishedStatement>> {
    val basis = statementBasis(statements)
    val result = mutableListOf<FinishedStatement>()
    for (page in plan.pages) {
        val previous = result.lastOrNull()?.statement?.id
        val signed = signWith(
            statements,
            page.copy(previous = previous),
            previous?.let(::listOf) ?: basis.prev.take(1),
            person,
            CUT_PAGE_LIMIT,
            basis.afterPages(page.index),
        )
        when (signed) {
            is Signed.Refused -> return signed
            is Signed.Done -> result += signed.value
        }
    }
    return Signed.Done(result)
}
