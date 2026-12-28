package com.artemchep.keyguard.feature.nativeaccount.give

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.FRAME_HEADER_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.FRAME_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderNames
import com.artemchep.keyguard.feature.nativeaccount.codec.Parts
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.messagePaddedSize
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState

/** What one frame carries of a padded message. */
private const val FRAME_ROOM = FRAME_LIMIT - FRAME_HEADER_SIZE

/** Orders a bundle's `deviceAdds` by their bytes: the frames of a test count bytes, not ids. */
private val countingNaming = object : BundleNaming {
    override fun deviceAddId(deviceAdd: PublicBytes): Id =
        Id.of(ByteArray(ID_BYTES) { deviceAdd.toByteArray().getOrElse(it) { 0 } })

    override fun headerNames(header: PublicBytes): HeaderNames = HeaderNames.None
}

private const val ID_BYTES = 32

/**
 * TEST ONLY: for each of [this] bundles, in order, the frame of the stream its last part ends at,
 * counting from the first bundle's first frame: each part as [Parts.bundle] cuts it, written as
 * a session's message, padded and cut into frames. A receiver judges a
 * bundle at its last part, so a cut after that many frames delivers the bundle.
 */
fun List<Bundle>.endFrames(): List<Int> {
    var at = 0
    return map { bundle ->
        Parts.bundle(bundle).forEach { part ->
            val bytes = SessionMessages.write(part, countingNaming).bytes.size
            at += (messagePaddedSize(bytes) + FRAME_ROOM - 1) / FRAME_ROOM
        }
        at
    }
}

/**
 * TEST ONLY: the object bytes of what [questions] hold, each [size] bytes long but those [sizes]
 * names, and each [payloadSizes] names for a payload: its id, a byte that says which kind it is,
 * then zeros. [idOf] tells the object a statement's bytes are of.
 */
class SizedBytes(
    private val questions: GiveQuestions,
    private val sizes: Map<Id, Int> = emptyMap(),
    private val payloadSizes: Map<Id, Int> = emptyMap(),
    private val size: Int = DEFAULT_SIZE,
) : ObjectBytes {
    private val held = questions.statements().asHoldings
    private val made = HashMap<PublicBytes, Id>()

    override fun statement(id: Id): PublicBytes? = bytesOf(id, STATEMENT, sizes[id] ?: size)
        .takeIf { held.holdsStatement(id) }

    override fun header(id: Id): PublicBytes? = bytesOf(id, HEADER, sizes[id] ?: size)
        .takeIf { questions.header(id) != null }

    override fun payload(id: Id): PublicBytes? = bytesOf(id, PAYLOAD, payloadSizes[id] ?: size)
        .takeIf { questions.payload(id) == PayloadState.Held }

    /** The id of the object whose bytes are [bytes], as made here. */
    fun idOf(bytes: PublicBytes): Id = made.getValue(bytes)

    /** The ids of the statements [bundle] carries. */
    fun statementsOf(bundle: Bundle): List<Id> = bundle.statements.map(::idOf)

    private fun bytesOf(
        id: Id,
        kind: Byte,
        size: Int,
    ): PublicBytes {
        val head = id.toByteArray()
        val raw = head.copyOf(maxOf(size, head.size + 1))
        raw[head.size] = kind
        return PublicBytes(raw).also { made[it] = id }
    }

    private companion object {
        const val DEFAULT_SIZE = 64
        const val STATEMENT: Byte = 1
        const val HEADER: Byte = 2
        const val PAYLOAD: Byte = 3
    }
}

/**
 * TEST ONLY: the frame at which the first of [bundles] that carries the statement [id] ends
 * ([endFrames]); null where none carries it.
 */
fun SizedBytes.frameOf(
    bundles: List<Bundle>,
    id: Id,
): Int? {
    val ends = bundles.endFrames()
    return bundles.indexOfFirst { id in statementsOf(it) }.takeIf { it >= 0 }?.let(ends::get)
}

/**
 * TEST ONLY: records in [this] what [ids] say the bundles carried and spared, as the app does
 * once they are given to the stream (`NativeHandOverMade.handedTo`).
 */
fun PeerHas.handed(ids: BundledIds) {
    ids.statements.forEach(::addStatement)
    ids.spared.forEach(::addSpared)
}
