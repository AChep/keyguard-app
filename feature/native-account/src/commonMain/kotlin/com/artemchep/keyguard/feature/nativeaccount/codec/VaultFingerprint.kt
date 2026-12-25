package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The groups of digits a fingerprint shows. */
private const val GROUPS = 6

/** The bytes of the hash each group is read from. */
private const val GROUP_BYTES = 5

/** The digits of a group. */
private const val GROUP_DIGITS = 5

private const val GROUP_MODULUS = 100_000L
private const val BYTE_MASK = 0xffL
private const val BITS_PER_BYTE = 8

/**
 * The fingerprint of an account, for people to compare in person or on a call: only shown,
 * never sent, signed or stored, and not of the format. Every device of every person of the
 * account works out the same one, as each holds the account's `genesis`:
 *
 *     hash  = H("display/vault-fingerprint", acct ‖ the host's signKey), 32 bytes
 *     group = bytes [5i, 5i + 5) of hash as a big-endian integer, modulo 100,000,
 *             written with five digits, for i in 0 until 6
 *
 * @property hash the 32 bytes, which a picture is drawn from.
 * @property groups the six groups of five digits, 30 in all.
 */
class VaultFingerprint private constructor(
    val hash: PublicBytes,
    val groups: List<String>,
) {
    override fun equals(other: Any?): Boolean = other is VaultFingerprint && hash == other.hash

    override fun hashCode(): Int = hash.hashCode()

    override fun toString(): String = "VaultFingerprint(${groups.joinToString(separator = " ")})"

    companion object {
        /**
         * The fingerprint of the account [acct], the id of its `genesis`, whose host signs with
         * [hostSignKey], the `signKey` of that `genesis`.
         */
        fun of(
            primitives: Primitives,
            acct: Id,
            hostSignKey: PublicBytes,
        ): VaultFingerprint {
            require(hostSignKey.size == KEY_SIZE) { "A signing key is $KEY_SIZE bytes." }
            val hash = primitives.hash(
                Labels.DISPLAY_VAULT_FINGERPRINT,
                acct.toByteArray() + hostSignKey.toByteArray(),
            )
            return VaultFingerprint(PublicBytes(hash), groupsOf(hash))
        }

        /** The six groups of five digits of [hash], at least 30 bytes, by the rule of [VaultFingerprint]. */
        fun groupsOf(hash: ByteArray): List<String> {
            require(hash.size >= GROUPS * GROUP_BYTES) { "A fingerprint reads ${GROUPS * GROUP_BYTES} bytes." }
            return List(GROUPS) { group ->
                val start = group * GROUP_BYTES
                val value = (start until start + GROUP_BYTES)
                    .fold(0L) { acc, i -> (acc shl BITS_PER_BYTE) or (hash[i].toLong() and BYTE_MASK) }
                (value % GROUP_MODULUS).toString().padStart(GROUP_DIGITS, '0')
            }
        }
    }
}
