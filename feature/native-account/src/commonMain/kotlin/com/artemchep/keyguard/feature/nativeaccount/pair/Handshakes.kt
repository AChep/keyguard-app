package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.Id

/** The suite's byte at the start of a pairing's stream: `Noise_XXhfs+psk3`. */
const val PAIR_SUITE: Int = 0x04

/** The suite's byte at the start of a session's stream: `Noise_KKhfs`. */
const val SESSION_SUITE: Int = 0x02

/** A nonce of the digits, and the handshake's hash. */
private const val NONCE_SIZE = 32
private const val KEY_SIZE = 32
private const val DIGITS_OKM_SIZE = 4
private const val DIGITS_MODULUS = 1_000_000L
private const val DIGITS = 6
private const val BYTE_MASK = 0xffL
private const val BITS_PER_BYTE = 8

/**
 * The bytes of the handshakes the app's Noise stream runs, and
 * the digits two people compare. The handshakes themselves are the app's: the module is
 * given the handshake's hash `hh` and the two public keys.
 */
class Handshakes(private val primitives: Primitives) {
    /**
     * The prologue of a pairing's `Noise_XXhfs+psk3` handshake: the bytes
     * of `kg-native/v1/pair`, a zero byte, the purpose, and the suite's byte, 0x04.
     */
    fun pairPrologue(purpose: PairingPurpose): ByteArray =
        primitives.labelledBytes(Labels.PAIR, byteArrayOf(purpose.code.toByte(), PAIR_SUITE.toByte()))

    /**
     * The prologue of a session's `Noise_KKhfs` handshake: the bytes of
     * `kg-native/v1/session-hybrid`, a zero byte, `acct`, the [initiator]'s device id, the
     * [responder]'s, and the suite's byte, 0x02. A device id is the id of its `deviceAdd`.
     */
    fun sessionPrologue(
        acct: Id,
        initiator: Id,
        responder: Id,
    ): ByteArray = primitives.labelledBytes(
        Labels.SESSION,
        acct.toByteArray() + initiator.toByteArray() + responder.toByteArray() + byteArrayOf(SESSION_SUITE.toByte()),
    )

    /** The commitment the showing device sends first: `H("sas-commit", the shower's nonce)`, 32 bytes. */
    fun commitment(showerNonce: ByteArray): PublicBytes {
        require(showerNonce.size == NONCE_SIZE) { "A nonce of the digits is $NONCE_SIZE bytes." }
        return PublicBytes(primitives.hash(Labels.SAS_COMMIT, showerNonce))
    }

    /** `true` if [revealed], the nonce the showing device revealed, fits the [commitment] it sent first. */
    fun fits(
        commitment: PublicBytes,
        revealed: PublicBytes,
    ): Boolean = revealed.size == NONCE_SIZE && commitment(revealed.toByteArray()) == commitment

    /**
     * The six digits:
     *
     *     okm    = HKDF-SHA256(key: the code's secret; salt: hh;
     *                          info: kg-native/v1/sas ‖ 0x00 ‖ purpose ‖ lower key ‖ higher key ‖
     *                                reader's nonce ‖ shower's nonce; 4 bytes)
     *     digits = okm as a big-endian integer, modulo 1,000,000, written with six digits
     *
     * The two keys are the X25519 keys of the handshake, the lower first, compared as bytes.
     */
    @Suppress("LongParameterList") // Each input of the format's digits.
    fun digits(
        codeSecret: ByteArray,
        hh: PublicBytes,
        purpose: PairingPurpose,
        readerKey: PublicBytes,
        showerKey: PublicBytes,
        readerNonce: PublicBytes,
        showerNonce: PublicBytes,
    ): String {
        require(readerKey.size == KEY_SIZE && showerKey.size == KEY_SIZE) { "A handshake's key is $KEY_SIZE bytes." }
        require(readerNonce.size == NONCE_SIZE && showerNonce.size == NONCE_SIZE) { "A nonce is $NONCE_SIZE bytes." }
        val (lower, higher) = listOf(readerKey, showerKey).map { Id.of(it.toByteArray()) }.sorted()
        val info = byteArrayOf(purpose.code.toByte()) + lower.toByteArray() + higher.toByteArray() +
            readerNonce.toByteArray() + showerNonce.toByteArray()
        val okm = primitives.kdfWithSalt(codeSecret, hh.toByteArray(), Labels.SAS, info, DIGITS_OKM_SIZE)
        val value = okm.fold(0L) { acc, byte -> (acc shl BITS_PER_BYTE) or (byte.toLong() and BYTE_MASK) }
        okm.fill(0)
        return (value % DIGITS_MODULUS).toString().padStart(DIGITS, '0')
    }

    companion object {
        /**
         * `true` if the device [me] starts a session's handshake with [peer]: the one with the
         * lower device id, compared as bytes.
         */
        fun initiatesSession(
            me: Id,
            peer: Id,
        ): Boolean = me < peer
    }
}

/** The reader sends its nonce only after Commit and confirms only after a matching Reveal. */
internal class ReaderConfirmation(
    primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    private val nonce: ByteArray,
) {
    private enum class State { New, AwaitCommit, AwaitReveal, AwaitOwnConfirm, Confirmed }

    private val handshakes = Handshakes(primitives)
    private var state = State.New
    private var commitment: PublicBytes? = null

    fun start(
        purpose: PairingPurpose,
        device: JoiningDevice,
    ): PairingFailure? {
        check(state == State.New) { "The pairing has started." }
        if (code.purpose != purpose) return PairingFailure.OtherPurpose
        val own = device.sessionKeys.publicKey.x25519Half()
        return if (handshake.peerKey != code.showerKey || handshake.ownKey != own) {
            PairingFailure.WrongKey
        } else {
            state = State.AwaitCommit
            null
        }
    }

    fun step(
        input: PairingInput,
        fail: (PairingFailure) -> PairingStep,
        arrived: (PairingMessage) -> PairingStep,
    ): PairingStep = when (input) {
        is PairingInput.Arrived -> input.read(code.purpose, fail) { message ->
            when {
                state == State.AwaitCommit && message is PairingMessage.Commit -> {
                    commitment = message.commitment
                    state = State.AwaitReveal
                    PairingStep(send = listOf(PairingMessages.write(PairingMessage.Nonce(PublicBytes(nonce)))))
                }

                state == State.AwaitReveal && message is PairingMessage.Reveal -> reveal(message.nonce, fail)

                state == State.Confirmed -> arrived(message)

                else -> fail(PairingFailure.OutOfTurn)
            }
        }

        PairingInput.DigitsRejected -> fail(PairingFailure.DigitsRejected)

        PairingInput.DigitsConfirmed -> if (state == State.AwaitOwnConfirm) {
            state = State.Confirmed
            PairingStep(send = listOf(PairingMessages.write(PairingMessage.Confirm)))
        } else {
            PairingStep()
        }

        is PairingInput.PersonKeys, is PairingInput.Signer, is PairingInput.Held -> PairingStep()
    }

    private fun reveal(
        showerNonce: PublicBytes,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep {
        if (!handshakes.fits(requireNotNull(commitment), showerNonce)) return fail(PairingFailure.CommitmentMismatch)
        val digits = handshakes.digits(
            codeSecret = code.secret,
            hh = handshake.hh,
            purpose = code.purpose,
            readerKey = handshake.ownKey,
            showerKey = handshake.peerKey,
            readerNonce = PublicBytes(nonce),
            showerNonce = showerNonce,
        )
        state = State.AwaitOwnConfirm
        return PairingStep(ask = PairingAsk.ShowDigits(digits))
    }
}

/** The showing device releases the first flow message only after both confirmations, in either order. */
internal class ShowerConfirmation(
    primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    private val nonce: ByteArray,
) {
    private enum class State { New, AwaitNonce, AwaitBoth, AwaitPeer, AwaitOwn, Confirmed }

    private val handshakes = Handshakes(primitives)
    private var state = State.New

    fun start(): PairingStep {
        state = State.AwaitNonce
        val commit = PairingMessage.Commit(handshakes.commitment(nonce))
        return PairingStep(send = listOf(PairingMessages.write(commit)))
    }

    fun step(
        input: PairingInput,
        fail: (PairingFailure) -> PairingStep,
        proceed: () -> PairingStep,
        arrived: (PairingMessage) -> PairingStep,
    ): PairingStep = when (input) {
        is PairingInput.Arrived -> input.read(code.purpose, fail) { message ->
            when {
                state == State.AwaitNonce && message is PairingMessage.Nonce -> reveal(message.nonce)

                state == State.AwaitBoth && message == PairingMessage.Confirm -> {
                    state = State.AwaitOwn
                    PairingStep()
                }

                state == State.AwaitPeer && message == PairingMessage.Confirm -> confirmed(proceed)

                state == State.Confirmed -> arrived(message)

                else -> fail(PairingFailure.OutOfTurn)
            }
        }

        PairingInput.DigitsRejected -> fail(PairingFailure.DigitsRejected)

        PairingInput.DigitsConfirmed -> ownConfirmation(proceed)

        is PairingInput.PersonKeys, is PairingInput.Signer, is PairingInput.Held -> PairingStep()
    }

    private fun ownConfirmation(proceed: () -> PairingStep): PairingStep = when (state) {
        State.AwaitBoth -> {
            state = State.AwaitPeer
            PairingStep()
        }

        State.AwaitOwn -> confirmed(proceed)

        else -> PairingStep()
    }

    private fun confirmed(proceed: () -> PairingStep): PairingStep {
        state = State.Confirmed
        return proceed()
    }

    private fun reveal(readerNonce: PublicBytes): PairingStep {
        val shower = PublicBytes(nonce)
        val digits = handshakes.digits(
            codeSecret = code.secret,
            hh = handshake.hh,
            purpose = code.purpose,
            readerKey = handshake.peerKey,
            showerKey = handshake.ownKey,
            readerNonce = readerNonce,
            showerNonce = shower,
        )
        state = State.AwaitBoth
        return PairingStep(
            send = listOf(PairingMessages.write(PairingMessage.Reveal(shower))),
            ask = PairingAsk.ShowDigits(digits),
        )
    }
}

/** Flow 1 reports an oversized batch object as a break of the message layout. */
private inline fun PairingInput.Arrived.read(
    purpose: PairingPurpose,
    fail: (PairingFailure) -> PairingStep,
    accept: (PairingMessage) -> PairingStep,
): PairingStep = when (val read = PairingMessages.read(message)) {
    is PairingRead.Ok -> accept(read.message)

    is PairingRead.Unknown -> fail(PairingFailure.OutOfTurn)

    PairingRead.Refused -> fail(PairingFailure.Malformed)

    PairingRead.TooLarge -> fail(
        if (purpose == PairingPurpose.AddDevice) PairingFailure.Malformed else PairingFailure.TooLarge,
    )
}
