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

    /**
     * The commitment the device that shows the code sends first: `H("sas-commit", the shower's
     * nonce)`, 32 bytes.
     */
    fun commitment(showerNonce: ByteArray): PublicBytes {
        require(showerNonce.size == NONCE_SIZE) { "A nonce of the digits is $NONCE_SIZE bytes." }
        return PublicBytes(primitives.hash(Labels.SAS_COMMIT, showerNonce))
    }

    /** `true` if [revealed], the nonce the device that shows the code revealed, fits its [commitment]. */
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
     * The two keys are the X25519 keys of the handshake, the lower first, compared as bytes. The
     * shower is the device that shows the code and the reader the one that reads it, whichever of
     * them has the account.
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

/** The two sides of a pairing, by which of them has the account when it starts. */
internal enum class PairingRole {
    /** The existing device: it has the account. */
    Member,

    /** The new device: the pairing gives it the account. */
    Joiner,
    ;

    /** `true` where this side shows the code of [purpose], and `false` where it reads the other side's. */
    fun showsCode(purpose: PairingPurpose): Boolean = when (purpose) {
        PairingPurpose.AddDevice, PairingPurpose.Invite, PairingPurpose.Recover -> this == Member
        PairingPurpose.Join -> this == Joiner
    }
}

/**
 * The start of every pairing, up to the point where both persons confirmed the same digits. Two
 * things decide what a side does, each on its own:
 *
 * - Who shows the code decides the order of the nonces ([NonceExchange]). The showing device sends
 *   Commit, the reading device Nonce, the showing device Reveal; then both show the digits.
 * - Who has the account ([role]) decides who waits. The new device sends Confirm once its own
 *   person confirmed. The existing device sends nothing of the account until its own person
 *   confirmed and the new device's Confirm arrived, in either order.
 *
 * Every other message meanwhile is out of turn.
 *
 * @param nonce this side's nonce of the digits, the caller's.
 */
internal class Confirmation(
    primitives: Primitives,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    nonce: ByteArray,
    private val role: PairingRole,
) {
    private enum class State { New, Exchanging, Confirming, Confirmed }

    private val showsCode = role.showsCode(code.purpose)
    private val exchange: NonceExchange = if (showsCode) {
        ShowerExchange(Handshakes(primitives), code, handshake, nonce)
    } else {
        ReaderExchange(Handshakes(primitives), code, handshake, nonce)
    }
    private var state = State.New
    private var ownConfirmed = false
    private var peerConfirmed = false

    /**
     * The first step of a new device: [start], once the code is of [purpose] and the handshake's
     * own key is the X25519 half of the [device]'s `sessionKey`.
     */
    fun start(
        purpose: PairingPurpose,
        device: JoiningDevice,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep = when {
        code.purpose != purpose -> fail(PairingFailure.OtherPurpose)
        handshake.ownKey != device.sessionKeys.publicKey.x25519Half() -> fail(PairingFailure.WrongKey)
        else -> start(fail)
    }

    /**
     * The first step: Commit on the showing device, nothing on the reading one. The code names the
     * showing device's key, so on either side that device must have used it in the handshake.
     */
    fun start(fail: (PairingFailure) -> PairingStep): PairingStep {
        check(state == State.New) { "The pairing has started." }
        val showerKey = if (showsCode) handshake.ownKey else handshake.peerKey
        if (showerKey != code.showerKey) return fail(PairingFailure.WrongKey)
        state = State.Exchanging
        return exchange.start()
    }

    /**
     * The step for [input]. After both confirmed, each message goes to [arrived].
     *
     * @param proceed what the existing device sends or asks as soon as both confirmed. The new
     * device passes none: once its own person confirmed, it has sent Confirm and waits.
     */
    fun step(
        input: PairingInput,
        fail: (PairingFailure) -> PairingStep,
        arrived: (PairingMessage) -> PairingStep,
        proceed: () -> PairingStep = { PairingStep() },
    ): PairingStep = when (input) {
        is PairingInput.Arrived -> input.read(code.purpose, fail) { message ->
            when (state) {
                State.New -> fail(PairingFailure.OutOfTurn)
                State.Exchanging -> exchange(message, fail)
                State.Confirming -> peerConfirmation(message, fail, proceed)
                State.Confirmed -> arrived(message)
            }
        }

        PairingInput.DigitsRejected -> fail(PairingFailure.DigitsRejected)

        PairingInput.DigitsConfirmed -> ownConfirmation(proceed)

        PairingInput.AccountAccepted, is PairingInput.PersonKeys, is PairingInput.Signer, is PairingInput.Held ->
            PairingStep()
    }

    private fun exchange(
        message: PairingMessage,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep {
        val step = exchange.step(message, fail)
        if (step.ask is PairingAsk.ShowDigits) state = State.Confirming
        return step
    }

    private fun ownConfirmation(proceed: () -> PairingStep): PairingStep {
        if (state != State.Confirming) return PairingStep()
        ownConfirmed = true
        return when (role) {
            PairingRole.Member -> memberConfirmation(proceed)

            PairingRole.Joiner -> {
                state = State.Confirmed
                PairingStep(send = listOf(PairingMessages.write(PairingMessage.Confirm)))
            }
        }
    }

    /** Only the new device sends Confirm, and once. */
    private fun peerConfirmation(
        message: PairingMessage,
        fail: (PairingFailure) -> PairingStep,
        proceed: () -> PairingStep,
    ): PairingStep {
        val expected = role == PairingRole.Member && !peerConfirmed && message == PairingMessage.Confirm
        if (!expected) return fail(PairingFailure.OutOfTurn)
        peerConfirmed = true
        return memberConfirmation(proceed)
    }

    private fun memberConfirmation(proceed: () -> PairingStep): PairingStep {
        if (!ownConfirmed || !peerConfirmed) return PairingStep()
        state = State.Confirmed
        return proceed()
    }
}

/**
 * How the two sides draw the nonces of the digits: the showing device commits to its own before it
 * sees the other's, so neither can steer the digits. The step that ends it asks to show them.
 */
private interface NonceExchange {
    fun start(): PairingStep

    fun step(
        message: PairingMessage,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep
}

/** On the showing device: Commit, and on the reader's Nonce, Reveal. */
private class ShowerExchange(
    private val handshakes: Handshakes,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    private val nonce: ByteArray,
) : NonceExchange {
    override fun start(): PairingStep {
        val commit = PairingMessage.Commit(handshakes.commitment(nonce))
        return PairingStep(send = listOf(PairingMessages.write(commit)))
    }

    override fun step(
        message: PairingMessage,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep {
        if (message !is PairingMessage.Nonce) return fail(PairingFailure.OutOfTurn)
        val showerNonce = PublicBytes(nonce)
        val digits = handshakes.digits(
            codeSecret = code.secret,
            hh = handshake.hh,
            purpose = code.purpose,
            readerKey = handshake.peerKey,
            showerKey = handshake.ownKey,
            readerNonce = message.nonce,
            showerNonce = showerNonce,
        )
        return PairingStep(
            send = listOf(PairingMessages.write(PairingMessage.Reveal(showerNonce))),
            ask = PairingAsk.ShowDigits(digits),
        )
    }
}

/** On the reading device: Nonce once Commit arrived, then a Reveal that fits the commitment. */
private class ReaderExchange(
    private val handshakes: Handshakes,
    private val code: NativePairingCode,
    private val handshake: PairingHandshake,
    private val nonce: ByteArray,
) : NonceExchange {
    private var commitment: PublicBytes? = null

    override fun start(): PairingStep = PairingStep()

    override fun step(
        message: PairingMessage,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep {
        val commitment = commitment
        return when {
            commitment == null && message is PairingMessage.Commit -> {
                this.commitment = message.commitment
                PairingStep(send = listOf(PairingMessages.write(PairingMessage.Nonce(PublicBytes(nonce)))))
            }

            commitment != null && message is PairingMessage.Reveal ->
                if (handshakes.fits(commitment, message.nonce)) {
                    PairingStep(ask = PairingAsk.ShowDigits(digits(message.nonce)))
                } else {
                    fail(PairingFailure.CommitmentMismatch)
                }

            else -> fail(PairingFailure.OutOfTurn)
        }
    }

    private fun digits(showerNonce: PublicBytes) = handshakes.digits(
        codeSecret = code.secret,
        hh = handshake.hh,
        purpose = code.purpose,
        readerKey = handshake.ownKey,
        showerKey = handshake.peerKey,
        readerNonce = PublicBytes(nonce),
        showerNonce = showerNonce,
    )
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
        if (purpose.isAddDevice) PairingFailure.Malformed else PairingFailure.TooLarge,
    )
}
