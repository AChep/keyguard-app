package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.account.minimumVersionOf
import com.artemchep.keyguard.feature.nativeaccount.codec.DeviceAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SettingsFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.X25519_KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld

// What an existing device checks of what it holds: in flows 2 and 3 the key
// of its own handshake, and that the bytes it sends are exactly its holdings; in all three that
// they fit what a new device takes.

/** Invitations and recovery both start with the genesis of the account the device holds. */
internal fun Statements.genesisOf(
    frozen: List<PublicBytes>,
    acct: Id,
): PublicBytes {
    val genesis = frozen.firstOrNull()?.takeIf { bytes ->
        val first = (read(bytes.toByteArray()) as? Read.Ok)?.value
        first != null && first.fields.kind is GenesisFields && first.id == acct
    }
    return requireNotNull(genesis) { "The statements start with the account's genesis." }
}

/** The X25519 half of the `sessionKey` in the `deviceAdd` of [held]'s device, as [statements] hold it. */
internal fun ownSessionKey(
    primitives: Primitives,
    held: StatementsHeld,
    statements: List<ByteArray>,
): PublicBytes? {
    val device = held.device ?: return null
    val codec = Statements(primitives)
    val bytes = statements.firstOrNull { codec.idOf(it) == device }
    val read = bytes?.let { (codec.read(it) as? Read.Ok)?.value }
    return read?.sessionKey()
}

private fun StatementObject.sessionKey(): PublicBytes? {
    val device = fields.kind as? DeviceAddFields ?: return null
    return device.sessionKey.x25519Half()
}

internal fun PublicBytes.x25519Half(): PublicBytes = PublicBytes.owning(toByteArray().copyOf(X25519_KEY_SIZE))

/** All three flows check the new device's keys before checking its signature. */
internal fun Signatures.deviceKeyRefusal(
    deviceAdd: StatementObject,
    peerKey: PublicBytes,
): PairingFailure? = when {
    !hasUsableKeys(deviceAdd) -> PairingFailure.UnusableKey
    deviceAdd.sessionKey() != peerKey -> PairingFailure.WrongKey
    else -> null
}

/**
 * The account's minimum version as [objects], the statements a device holds read from their
 * bytes, `genesis` first, give it: [minimumVersionOf] the statements
 * of them that count for it, the `genesis` and every `settings` of the account that the host
 * signed, its signature checked under the key in `genesis` (a host's statement counts by its
 * signature alone). One rule with `AccountState.minimumVersion`, whose floor is format 1 whatever
 * the build implements; format 1's where the first is no `genesis`.
 */
internal fun minimumOf(
    primitives: Primitives,
    objects: List<StatementObject?>,
): ULong {
    val genesis = objects.firstOrNull()
    val fields = genesis?.fields?.kind as? GenesisFields ?: return minimumVersionOf(emptyList())
    val signatures = Signatures(primitives)
    val settings = objects.mapNotNull { statement ->
        if (statement?.fields?.kind !is SettingsFields) return@mapNotNull null
        val common = statement.fields.common
        val byHost = common.acct == genesis.id && common.by == genesis.id
        val checked = signatures.checkStatement(statement, fields.publicKey).takeIf { byHost && it.person }
        checked?.let(statement::toStatement)
    }
    return minimumVersionOf(settings + genesis.toStatement(signatures.checkStatement(genesis, fields.publicKey)))
}

/**
 * `true` if [objects], statements or recovery boxes, fit Statements or Boxes messages and the
 * limits of the reader: each of 1 to 262,144 bytes, at most
 * [PAIRING_STATEMENTS_COUNT_LIMIT] of them and [PAIRING_STATEMENTS_LIMIT] bytes in all.
 */
internal fun fitsPairing(objects: List<PublicBytes>): Boolean = fitsPairingSizes(objects.indices.map(objects::lengthAt))

/** [fitsPairing] of objects of these [sizes], in bytes, for a reader that takes at most [bytes] and [count]. */
internal fun fitsPairingSizes(
    sizes: List<Int>,
    bytes: Int = PAIRING_STATEMENTS_LIMIT,
    count: Int = PAIRING_STATEMENTS_COUNT_LIMIT,
): Boolean = sizes.size <= count && sizes.all { it in 1..OBJECT_LIMIT } &&
    PairingSize(sizes.size.toLong(), sizes.sumOf { it.toLong() }).fits(bytes, count)

/**
 * The [frozen] bytes to be sent, read as the statements [now] holds. Each must be a statement of
 * [acct], none twice, and their ids are exactly those of the statements [now] holds. Null
 * where they are not.
 */
@Suppress("ReturnCount") // The first that is not of the state ends the check.
internal fun readHeld(
    codec: Statements,
    acct: Id,
    now: StatementsHeld,
    frozen: List<PublicBytes>,
): List<StatementObject>? {
    val bytes = frozen.originals()
    val ids = HashSet<Id>()
    fun at(index: Int) = (codec.read(bytes[index]) as? Read.Ok)?.value
    for (index in bytes.indices) {
        val read = at(index) ?: return null
        if (read.accountId != acct || !ids.add(read.id)) return null
    }
    return if (ids == now.statements.keys) indexed(bytes.size) { checkNotNull(at(it)) } else null
}

/** Recheck eligibility and the same device's key against the objects just read by [readHeld]. */
internal fun freshRefusal(
    objects: List<StatementObject>,
    now: StatementsHeld,
    ownKey: PublicBytes,
    refusal: PairingFailure?,
): PairingFailure? = when {
    refusal == PairingFailure.BelowMinimum -> refusal
    refusal != null -> PairingFailure.StateChanged
    objects.firstOrNull { it.id == now.device }?.sessionKey() != ownKey -> PairingFailure.StateChanged
    else -> null
}
