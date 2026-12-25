package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.KEY_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee

// What both sides of flow 2 share.

/**
 * The person an invitee's device makes before it pairs: three secrets of 32 bytes from the
 * system's generator, and [key], which signs with [signingSeed] by Ed25519; the flow adds the
 * ML-DSA-65 half of the person's signatures ([personSigningKey]). The arrays are the caller's,
 * which keeps them securely and wipes them: the flow reads them, copies none it keeps, and sends
 * none.
 *
 * @property signingSeed the person's Ed25519 seed.
 * @property sealingSecret the person's sealing secret.
 * @property kitCode the recovery kit's code.
 */
class JoiningPerson(
    val signingSeed: ByteArray,
    val sealingSecret: ByteArray,
    val kitCode: ByteArray,
    val key: SigningKey,
) {
    init {
        require(listOf(signingSeed, sealingSecret, kitCode).all { it.size == KEY_SIZE }) {
            "Each secret of a joining person is $KEY_SIZE bytes."
        }
    }

    override fun toString(): String = "JoiningPerson"
}

/**
 * The signature of flow 2's message 2: `sig = PSign(new signing key, "sig/join", acct ‖ hh ‖
 * signKey ‖ sealKey ‖ kit ‖ pqSignKey)`. It names `hh`, so it shows that the device the host
 * compared digits with holds both keys it asks to be added with, and is of no use in another
 * pairing.
 */
internal class JoinSignatures(private val primitives: Primitives) {
    /** The bytes signed: `acct ‖ hh ‖ signKey ‖ sealKey ‖ kit ‖ pqSignKey`. */
    fun signed(
        acct: Id,
        hh: PublicBytes,
        invitee: Invitee,
    ): ByteArray = acct.toByteArray() + hh.toByteArray() + invitee.signKey.toByteArray() +
        invitee.sealKey.toByteArray() + invitee.kit.toByteArray() + invitee.pqSignKey.toByteArray()

    fun sign(
        key: PersonSigningKey,
        acct: Id,
        hh: PublicBytes,
        invitee: Invitee,
    ): PublicBytes = PublicBytes(primitives.signPerson(key, Labels.SIG_JOIN, signed(acct, hh, invitee)))

    /** `true` if [signature] is the invitee's over this account, this handshake and these keys, by the strict rules. */
    fun check(
        acct: Id,
        hh: PublicBytes,
        invitee: Invitee,
        signature: PublicBytes,
    ): Boolean = primitives.verifyPerson(invitee.publicKey, Labels.SIG_JOIN, signed(acct, hh, invitee), signature)
}

/** The numbers of flow 2's messages. */
internal object InviteMessages {
    const val GENESIS = 1uL
    const val JOIN = 2uL
    const val PERSON_ADD = 3uL
    const val DEVICE_ADD = 4uL
}
