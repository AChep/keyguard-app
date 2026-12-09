package com.artemchep.keyguard.android

import com.artemchep.keyguard.common.model.MasterSession
import kotlin.time.Instant

/**
 * Whether the vault session itself already proves the user is present, which lets
 * a screen skip its own verification gate.
 *
 * True only when the session was created *after* the screen started at [startedAt]
 * **and** the master password was typed rather than restored: the user authenticated
 * seconds ago, on this very screen, so asking again asks the same question twice. A
 * session restored from disk ([MasterSession.Key.Persisted]) proves nothing about who
 * is holding the phone, and one that predates [startedAt] was not created for this
 * screen — both keep the gate.
 *
 * Mirrors the rule `PasskeyGetActivity` applies to `requiresUserVerification`.
 */
fun isUserVerifiedBySession(
    session: MasterSession.Key,
    startedAt: Instant,
): Boolean = session.createdAt > startedAt &&
        session.origin is MasterSession.Key.Authenticated
