package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The primitives a test's ends are made with: the fake hash ([FakeCrypto]) under the test's labels. */
val TEST_ENDS_PRIMITIVES = Primitives(FakeCrypto())

/** A person's row of ends with [tips], of a device that holds [held] of that person: its count and digest. */
fun rowOf(
    tips: Collection<Id>,
    held: Collection<Id> = tips,
): StatementRow = StatementRow.of(tips, held, TEST_ENDS_PRIMITIVES)

/** Ends with these tips of each person, of a device that holds those alone ([rowOf]), and these [chains]. */
fun endsOf(
    statements: Map<Id, Collection<Id>>,
    chains: Map<ChainId, Collection<Id>> = emptyMap(),
): Ends = Ends.of(statements.mapValues { rowOf(it.value) }, chains)
