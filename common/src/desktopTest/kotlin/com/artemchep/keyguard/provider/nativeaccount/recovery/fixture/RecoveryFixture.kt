package com.artemchep.keyguard.provider.nativeaccount.recovery.fixture

import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_COUNT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingFailure
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMessage
import kotlinx.io.Source
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable

internal enum class Target { Small, Warning, Last, Over }

internal enum class Workload(
    val history: Target = Target.Small,
    val boxes: Target = Target.Small,
    val failure: PairingFailure? = null,
) {
    Household,
    Shorter,
    Missing(failure = PairingFailure.NothingToRecover),
    HistoryWarning(Target.Warning),
    HistoryLast(Target.Last),
    HistoryOver(Target.Over, failure = PairingFailure.TooLarge),
    BoxesWarning(boxes = Target.Warning),
    BoxesLast(boxes = Target.Last),
    BoxesOver(boxes = Target.Over, failure = PairingFailure.TooLarge),
    BothWarning(Target.Warning, Target.Warning),
    BothLast(Target.Last, Target.Last),
}

@Serializable
internal data class RecoverySize(
    val count: Int,
    val bytes: Int,
    val nextBytes: Int = 0,
) {
    fun checkTarget(
        target: Target,
        last: Int,
    ) {
        val limit = PAIRING_STATEMENTS_LIMIT
        val warning = (limit * 4 + 4) / 5
        require(count in 1..PAIRING_STATEMENTS_COUNT_LIMIT)
        require(
            when (target) {
                Target.Small -> bytes < warning
                Target.Warning -> bytes - last < warning && bytes in warning..limit
                Target.Last -> bytes <= limit && nextBytes in 1..OBJECT_LIMIT && bytes + nextBytes > limit
                Target.Over -> bytes > limit && bytes - last <= limit
            },
        ) { "Wrong recovery target $target ($count records, $bytes bytes)" }
    }
}

@Serializable
internal data class RecoveryManifest(
    val revision: String,
    val seed: Int,
    val scenario: Workload,
    val statements: RecoverySize,
    val boxes: RecoverySize,
    val match: Int?,
    val expected: String,
    val format: Int,
)

/** Test input only. All four header fields, including the synthetic kit, are kept out of the manifest. */
internal class RecoveryFixture(private val input: Source) : AutoCloseable {
    val helper = PublicBytes(input.readByteArray(32))
    val account = Id.of(input.readByteArray(32))
    val person = Id.of(input.readByteArray(32))
    val code = input.readByteArray(32)

    override fun close() = code.fill(0)

    /** Independent pass over the file, outside the timed process. Match positions are one-based. */
    fun preflight(
        manifest: RecoveryManifest,
        kit: RecoveryKit,
    ) {
        val scenario = manifest.scenario
        require(manifest.format == 1 && manifest.revision.isNotBlank())
        require(manifest.expected == (scenario.failure?.name ?: "Recovered"))
        recount(manifest.statements, scenario.history) { _, _ -> }
        var match: Int? = null
        recount(manifest.boxes, scenario.boxes) { index, bytes ->
            val box = (kit.readBox(bytes) as Read.Ok).value
            require(box.fields.acct == account)
            if (box.fields.person == person) {
                require(match == null)
                match = index
            }
        }
        require(input.exhausted())
        require(match == manifest.match)
        require(
            match == when (scenario) {
                Workload.Missing -> null
                Workload.Household -> 1
                else -> manifest.boxes.count
            },
        )
    }

    private fun recount(
        size: RecoverySize,
        target: Target,
        inspect: (Int, ByteArray) -> Unit,
    ) {
        var count = 0
        var total = 0
        var last = 0
        while (true) {
            val bytes = next() ?: break
            last = bytes.size
            total += last
            require(++count <= PAIRING_STATEMENTS_COUNT_LIMIT && total <= PAIRING_STATEMENTS_LIMIT + OBJECT_LIMIT)
            inspect(count, bytes)
        }
        require(size.count == count && size.bytes == total) { "Expected $size, read $count records and $total bytes" }
        size.checkTarget(target, last)
    }

    /** Stop reading immediately when a batch ends the pairing. One bounded message per object. */
    fun receive(send: (PairingMessage) -> Boolean) {
        while (true) {
            val bytes = next() ?: break
            if (!send(PairingMessage.Statements(listOf(PublicBytes(bytes))))) return
        }
        while (true) {
            val bytes = next() ?: break
            if (!send(PairingMessage.Boxes(listOf(PublicBytes(bytes))))) return
        }
        require(input.exhausted())
    }

    private fun next(): ByteArray? {
        val size = input.readInt()
        if (size == 0) return null
        require(size in 1..OBJECT_LIMIT)
        return input.readByteArray(size)
    }
}
