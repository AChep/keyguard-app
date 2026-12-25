package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The plan of a `revoke` of [grant], a live grant, from the state of [questions]. */
internal fun HostStatementWriter.planRevoke(
    questions: GiveQuestions,
    grant: Id,
): Planned<RemovalPlan> = plan(questions, RemovalTarget.Revoke(grant))

/**
 * The plan of a `personRemove` of [removed], a person a `personAdd` the device holds made,
 * not the host; also one removed already.
 */
internal fun HostStatementWriter.planPersonRemove(
    questions: GiveQuestions,
    removed: Id,
): Planned<RemovalPlan> = plan(questions, RemovalTarget.PersonRemove(removed))

/** The plan of a `deviceCut` of [device], any device whose `deviceAdd` counts. */
internal fun HostStatementWriter.planDeviceCut(
    questions: GiveQuestions,
    device: Id,
): Planned<RemovalPlan> = plan(questions, RemovalTarget.DeviceCut(device))

/** Plans a `revoke` of [grant] from the state of [questions] as it is now, and signs that plan. */
internal fun HostStatementWriter.revoke(
    questions: GiveQuestions,
    grant: Id,
    person: PersonSigner,
    sources: SealingSources,
): Signed<SignedRemoval> = remove(questions, RemovalTarget.Revoke(grant), person, sources)

/** Plans a `personRemove` of [removed] from the state of [questions] as it is now, and signs that plan. */
internal fun HostStatementWriter.personRemove(
    questions: GiveQuestions,
    removed: Id,
    person: PersonSigner,
    sources: SealingSources,
): Signed<SignedRemoval> = remove(questions, RemovalTarget.PersonRemove(removed), person, sources)

/** Plans a `deviceCut` of [device] from the state of [questions] as it is now, and signs that plan. */
internal fun HostStatementWriter.deviceCut(
    questions: GiveQuestions,
    device: Id,
    person: PersonSigner,
    sources: SealingSources,
): Signed<SignedRemoval> = remove(questions, RemovalTarget.DeviceCut(device), person, sources)
