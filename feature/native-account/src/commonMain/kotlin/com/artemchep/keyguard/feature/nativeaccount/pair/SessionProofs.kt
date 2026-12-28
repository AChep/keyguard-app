package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.PERSON_SIGNATURE_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes

/**
 * Mutual proof of the device signing keys after Noise. The final
 * handshake hash commits to the account, ordered device ids, suite and fresh exchange.
 * Each role signs under its own label. The peer's keys come from its held deviceAdd.
 */
class SessionProofs(
    private val primitives: Primitives,
    private val signer: PersonSigningKey,
    private val peer: PersonPublicKey,
) {
    fun sign(
        handshakeHash: ByteArray,
        initiator: Boolean,
    ): ByteArray {
        require(handshakeHash.size == HASH_SIZE)
        return primitives.signPerson(signer, label(initiator), handshakeHash)
    }

    fun verify(
        handshakeHash: ByteArray,
        initiator: Boolean,
        proof: ByteArray,
    ): Boolean = handshakeHash.size == HASH_SIZE && proof.size == PERSON_SIGNATURE_SIZE &&
        primitives.verifyPerson(peer, label(initiator), handshakeHash, PublicBytes(proof))

    private fun label(initiator: Boolean): String =
        if (initiator) Labels.SIG_SESSION_INITIATOR else Labels.SIG_SESSION_RESPONDER

    private companion object {
        const val HASH_SIZE = 32
    }
}
