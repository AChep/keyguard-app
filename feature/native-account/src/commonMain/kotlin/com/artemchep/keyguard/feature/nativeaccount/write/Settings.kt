package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.SettingsFields
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.VaultIconChange
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

/**
 * A `settings` that raises the account's minimum version to [version], signed by an active
 * device of the host, in either type of account. Signed only for a version this build
 * implements ([StatementRefusal.VersionNotImplemented]) and above the present minimum
 * ([StatementRefusal.VersionNotAbove]). It is written in the format of the minimum it
 * raises from, so that every build still allowed reads it: this build writes format 1, and
 * refuses where the minimum is of a later format. It carries no keys part, takes `n` and
 * `prev` as every statement does, and is at most [REMOVAL_LIMIT] bytes, naming fewer ids in
 * `prev` where it must: an eligible device can receive it in one mailbox item. [genesis] as
 * for [StatementWriter.create].
 */
fun StatementWriter.settings(
    statements: StatementsHeld,
    version: ULong,
    person: PersonSigner,
    genesis: ByteArray,
): Signed<FinishedStatement> {
    val minimum = statements.stateFor(implemented).minimumVersion
    val refusal = hostKindRefusal(statements, implemented) ?: when {
        version > implemented -> StatementRefusal.VersionNotImplemented
        version <= minimum -> StatementRefusal.VersionNotAbove
        version - minimum != 1uL || minimum != FORMAT_VERSION -> StatementRefusal.VersionNotImplemented
        else -> signerRefusal(statements, person, genesis)
    }
    if (refusal != null) return Signed.Refused(refusal)
    return sign(statements, SettingsFields(version), person, limit = REMOVAL_LIMIT)
}

/** Update only the shared vault icon. Signing this decision never raises the minimum. */
fun StatementWriter.vaultIcon(
    statements: StatementsHeld,
    icon: VaultIconChange,
    person: PersonSigner,
    genesis: ByteArray,
): Signed<FinishedStatement> {
    val minimum = statements.stateFor(implemented).minimumVersion
    val refusal = hostKindRefusal(statements, implemented) ?: when {
        statements.account.type != AccountType.Shareable -> StatementRefusal.PrivateAccount
        minimum != FORMAT_VERSION -> StatementRefusal.VersionNotImplemented
        else -> signerRefusal(statements, person, genesis)
    }
    if (refusal != null) return Signed.Refused(refusal)
    return sign(statements, SettingsFields(minimum, icon), person, limit = REMOVAL_LIMIT)
}
