package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.TEST_ENDS_PRIMITIVES
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// TEST ONLY: the questions that take the giver's state ([GiverState]), asked of statements
// alone, each with a giver's state of its own. The app shares one state for each snapshot.

/** [mailboxReceivers] of the device of [statements]. */
fun mailboxReceivers(
    statements: StatementsHeld,
    lastMet: (Id) -> Long?,
    now: Long,
): MailboxReceivers = mailboxReceivers(GiverState.of(statements, TEST_ENDS_PRIMITIVES), lastMet, now)

/** [rooms] of the device of [statements]. */
fun rooms(
    statements: StatementsHeld,
    lastMet: (Id) -> Long?,
    now: Long,
): List<Id> = rooms(GiverState.of(statements, TEST_ENDS_PRIMITIVES), lastMet, now)

/** [roomCandidates] of the device of [statements]. */
fun roomCandidates(
    statements: StatementsHeld,
    lastMet: (Id) -> Long?,
    now: Long,
): RoomCandidates = roomCandidates(GiverState.of(statements, TEST_ENDS_PRIMITIVES), lastMet, now)

/** The peer's view for tests that start from statements alone. */
@Suppress("FunctionNaming")
internal fun PeerView(
    statements: StatementsHeld,
    peer: Id,
    recordedPerson: Id? = null,
): PeerView = PeerView(GiverState.of(statements, TEST_ENDS_PRIMITIVES), peer, recordedPerson)
