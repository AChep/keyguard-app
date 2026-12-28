package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id

// Relay identifiers derive from `dh`, the X25519 secret that the two
// session keys share,
//
//     room       = KDF(dh, "room",       acct ‖ lower device id ‖ higher device id, 32)
//     slot       = KDF(dh, "mailbox-id", acct ‖ from ‖ to, 32)
//     signalling = KDF(dh, "signal",     acct ‖ lower device id ‖ higher device id, 64)
//
// and in signalling the device with the lower device id goes by `0`, the other by `1`.

/** A room's name and a slot's name. */
private const val NAME_SIZE = 32

/** The key signalling in a room is sealed under, as linked devices seal theirs. */
private const val SIGNAL_KEY_SIZE = 64

/** The name the device that shows a pairing's code goes by in the pairing's room. */
const val SHOWER_SIGNAL_NAME: Int = 0

/** The name the device that reads a pairing's code goes by. */
const val READER_SIGNAL_NAME: Int = 1

/**
 * What the relay is given for two devices of one account, as one of
 * them works it out. Nothing here names the account or a device.
 *
 * @property room the room's name.
 * @property signalKey the 64-byte key signalling in the room is sealed under: the caller's
 * to hand to the transport and to wipe. It is not printed.
 * @property toPeer the name of the mailbox slot for what this device leaves the peer.
 * @property fromPeer the name of the slot for what the peer leaves this device.
 * @property signalName the name this device goes by in signalling: `0` where its device id
 * is the lower, `1` where it is the higher.
 */
class RelayNames(
    val room: PublicBytes,
    val signalKey: ByteArray,
    val toPeer: PublicBytes,
    val fromPeer: PublicBytes,
    val signalName: Int,
) {
    override fun toString(): String =
        "RelayNames(room=$room, toPeer=$toPeer, fromPeer=$fromPeer, signalName=$signalName)"

    companion object {
        /**
         * The names of the pair of [me] and [peer], the ids of their `deviceAdd` statements, in
         * [acct]. [mine] are this device's session keys (`SealingKeys.of` of its session
         * secret); [peerSessionKey] is the `sessionKey` of the peer's `deviceAdd`, of which the
         * X25519 half is used. `dh` is made here and wiped before this returns.
         *
         * Null where the two are one device, the peer's key is not a public sealing key, or
         * `dh` is all zeros, which a key of small order gives: such a key is malformed when it
         * arrives, so a device that checked it never meets one.
         */
        fun of(
            primitives: Primitives,
            mine: SealingKeys,
            peerSessionKey: PublicBytes,
            acct: Id,
            me: Id,
            peer: Id,
        ): RelayNames? = of(primitives, mine.x25519Secret, peerSessionKey, acct, me, peer)

        /** As above, for a link that already holds the session's X25519 secret. The caller wipes it. */
        fun of(
            primitives: Primitives,
            x25519Secret: ByteArray,
            peerSessionKey: PublicBytes,
            acct: Id,
            me: Id,
            peer: Id,
        ): RelayNames? {
            require(x25519Secret.size == X25519_KEY_SIZE)
            val dh = peerSessionKey
                .takeIf { me != peer && it.size == SEALING_KEY_SIZE }
                ?.let { primitives.crypto.x25519(x25519Secret, it.toByteArray().copyOf(X25519_KEY_SIZE)) }
                ?: return null
            return try {
                val (lower, higher) = if (me < peer) me to peer else peer to me
                val pair = acct.toByteArray() + lower.toByteArray() + higher.toByteArray()
                RelayNames(
                    room = PublicBytes(primitives.kdf(dh, Labels.ROOM, pair, NAME_SIZE)),
                    toPeer = slot(primitives, dh, acct, from = me, to = peer),
                    fromPeer = slot(primitives, dh, acct, from = peer, to = me),
                    signalName = if (me < peer) 0 else 1,
                    // Derive the secret last so a failed slot derivation cannot strand it.
                    signalKey = primitives.kdf(dh, Labels.SIGNAL, pair, SIGNAL_KEY_SIZE),
                )
            } finally {
                dh.fill(0)
            }
        }

        private fun slot(
            primitives: Primitives,
            dh: ByteArray,
            acct: Id,
            from: Id,
            to: Id,
        ): PublicBytes {
            val context = acct.toByteArray() + from.toByteArray() + to.toByteArray()
            return PublicBytes(primitives.kdf(dh, Labels.MAILBOX_ID, context, NAME_SIZE))
        }
    }
}
