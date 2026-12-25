package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes

internal enum class Side { Shower, Reader }

/** Run both pairing machines over the real framing code. Each flow supplies the replies and any edits in transit. */
internal open class PairingExchange(
    private val showing: PairingMachine,
    private val reading: PairingMachine,
) {
    val ends = mutableMapOf<Side, PairingEnd>()
    val digits = mutableMapOf<Side, String>()

    private val writers = Side.entries.associateWith { FrameWriter() }
    private val joiners = Side.entries.associateWith { FrameJoiner() }
    private val queue = ArrayDeque<Pair<Side, PairingInput>>()

    fun failure(side: Side): PairingFailure? = (ends[side] as? PairingEnd.Failed)?.failure

    private fun send(
        side: Side,
        message: MessageBytes,
    ) {
        val other = if (side == Side.Shower) Side.Reader else Side.Shower
        for (frame in writers.getValue(side).frames(message)) {
            when (val joined = joiners.getValue(other).accept(frame)) {
                is Joined.Message -> joined.messages.forEach { queue += other to PairingInput.Arrived(it) }
                Joined.More -> Unit
                is Joined.Refused -> error("The frames broke: ${joined.reason}")
            }
        }
    }

    protected fun exchange(
        deliver: (Side, MessageBytes) -> MessageBytes,
        answer: (Side, PairingAsk) -> PairingInput?,
        onInput: (PairingInput) -> Unit = {},
        onStep: (Side, PairingInput?, PairingStep) -> Unit = { _, _, _ -> },
    ) {
        fun handle(
            side: Side,
            step: PairingStep,
            input: PairingInput? = null,
        ) {
            onStep(side, input, step)
            step.send.forEach { send(side, deliver(side, it)) }
            step.ask?.let { ask ->
                if (ask is PairingAsk.ShowDigits) digits[side] = ask.digits
                answer(side, ask)?.let { queue += side to it }
            }
            step.end?.let { ends[side] = it }
        }

        handle(Side.Shower, showing.start())
        handle(Side.Reader, reading.start())
        var steps = 0
        while (queue.isNotEmpty() && steps++ < 100) {
            val (side, input) = queue.removeAt(0)
            onInput(input)
            val machine = if (side == Side.Shower) showing else reading
            handle(side, machine.step(input), input)
        }
    }
}

internal fun flowOf(message: MessageBytes): PairingMessage.Flow? =
    (PairingMessages.read(message) as? PairingRead.Ok)?.message as? PairingMessage.Flow

internal fun isFlow(
    message: MessageBytes,
    number: Int,
): Boolean = message.type == PairingTypes.FLOW && flowOf(message)?.number == number.toULong()
