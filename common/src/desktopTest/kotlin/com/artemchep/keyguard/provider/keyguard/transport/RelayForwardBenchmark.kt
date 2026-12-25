package com.artemchep.keyguard.provider.keyguard.transport

import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * TEST ONLY: how fast relay-forwarded streams move data against the limits of the production
 * relay, as the app's client runs them (`RelayHub` over `TestRelayWire`), at several round
 * trips. Device B writes, device A reads as fast as data arrives: A's receive credit is what
 * is measured. Each WebSocket of a device holds all its rooms, as an account's rooms do.
 *
 * - one stream that moves [MIB_PROPERTY] MiB;
 * - four streams at once, one per room, a quarter of that each;
 * - sixteen rooms: twelve streams carry one message and then wait, then four streams move
 *   a quarter each; a stream that does not finish within [STARVED_AFTER] is reported.
 *
 * It runs only by the task `relayForwardBenchmark`, which writes a report in Markdown.
 */
class RelayForwardBenchmark {
    private class Result(
        val rtt: Long,
        val name: String,
        val time: Duration,
        val bytes: Long,
        val credit: Int?,
        /** The credit the streams held, on average while the case ran. */
        val held: Double?,
        val peakBytes: Long,
        val peakFrames: Int,
        val slowConsumers: Int,
        val note: String,
    )

    @Test
    fun benchmark() {
        val report = System.getProperty(REPORT_PROPERTY)
        if (report == null) {
            println("Skipped: run the task relayForwardBenchmark.")
            return
        }
        val rtts = (System.getProperty(RTTS_PROPERTY) ?: DEFAULT_RTTS).split(',').map { it.trim().toLong() }
        val mib = System.getProperty(MIB_PROPERTY)?.toInt() ?: DEFAULT_MIB
        val results = rtts.flatMap { rtt ->
            listOf(
                measure("1 stream, $mib MiB", rtt, rooms = 1) { a, b -> move(a, b, listOf(0), mib * MIB) },
                measure("4 streams at once, ${mib * MIB / 4 / KIB} KiB each", rtt, rooms = 4) { a, b ->
                    move(a, b, (0 until 4).toList(), mib * MIB / 4)
                },
                measure("16 rooms: 12 idle, then 4 move ${mib * MIB / 4 / KIB} KiB each", rtt, rooms = 16) { a, b ->
                    idleThenMove(a, b, mib * MIB / 4)
                },
            )
        }
        val text = buildString {
            appendLine("# Relay-forwarded streams")
            appendLine()
            appendLine(
                "Production relay limits (`${TestRelay.PRODUCTION_LIMITS}`), the client's pace, " +
                    "messages of ${MESSAGE_SIZE.grouped()} bytes (a whole session frame), an instant reader. " +
                    "The round trip is the forwarded frames' delay both ways. Credit: the receive credit of " +
                    "the reading device's connection, in frames, and how much of it the streams held on " +
                    "average while the case ran. Peak: the most the relay queued for that connection at once.",
            )
            appendLine()
            appendLine(
                "| Round trip | Case | Time | Throughput | Credit | Held on average | Peak queued " +
                    "| Slow consumers | Note |",
            )
            appendLine("| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | --- |")
            results.forEach { r ->
                val seconds = r.time.inWholeMilliseconds / MILLIS_PER_SECOND
                val rate = if (seconds > 0.0) "%.2f MiB/s".format(r.bytes / seconds / MIB) else "—"
                appendLine(
                    "| ${r.rtt} ms | ${r.name} | " +
                        "${"%.2f".format(seconds)} s | $rate | ${r.credit ?: "—"} | " +
                        "${r.held?.let { "%.1f".format(it) } ?: "—"} | " +
                        "${r.peakBytes.grouped()} B, ${r.peakFrames} frames | ${r.slowConsumers} | ${r.note} |",
                )
            }
        }
        File(report).apply { parentFile.mkdirs() }.writeText(text)
        println(text)
    }

    /** Runs [block] between two devices with [rooms] rooms each, at the round trip [rtt]. */
    private fun measure(
        name: String,
        rtt: Long,
        rooms: Int,
        block: suspend CoroutineScope.(reader: TestRelayDevice, writer: TestRelayDevice) -> String,
    ): Result = runBlocking(Dispatchers.Default) {
        val relay = TestRelay()
        relay.forwardDelayMs = rtt / 2
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val (a, b) = withTimeout(JOIN_TIMEOUT) { TestRelayDevice.pair(relay, scope, rooms) }
            started = TimeSource.Monotonic.markNow()
            // What the streams hold, sampled while the case runs.
            val samples = mutableListOf<Int>()
            val sampler = launch {
                while (true) {
                    a.credit?.let { credit -> samples += credit.total - credit.free }
                    delay(SAMPLE_MS)
                }
            }
            val note = withTimeoutOrNull(CASE_TIMEOUT) { block(a, b) } ?: "did not finish within $CASE_TIMEOUT"
            sampler.cancelAndJoin()
            val time = started.elapsedNow()
            Result(
                rtt = rtt,
                name = name,
                time = time,
                bytes = movedBytes,
                credit = a.credit?.total,
                held = samples.takeIf { it.isNotEmpty() }?.average(),
                peakBytes = a.outbox.peakBytes,
                peakFrames = a.outbox.peakFrames,
                slowConsumers = relay.slowConsumers.get(),
                note = note,
            )
        } finally {
            scope.cancel()
        }
    }

    /** The bytes the last case moved. */
    @Volatile
    private var movedBytes = 0L

    /** When the measured part of the last case started. */
    @Volatile
    private var started: TimeMark = TimeSource.Monotonic.markNow()

    /** B moves [bytes] to A on one stream in each of the [rooms], all at once. */
    private suspend fun CoroutineScope.move(
        a: TestRelayDevice,
        b: TestRelayDevice,
        rooms: List<Int>,
        bytes: Int,
    ): String {
        val streams = rooms.map { index -> TestRelayDevice.open(a.rooms[index], b.rooms[index]) }
        movedBytes = 0L
        streams.map { (reader, writer) -> async { pump(reader, writer, bytes) } }.awaitAll()
        movedBytes = rooms.size.toLong() * bytes
        return ""
    }

    /**
     * Twelve rooms open a stream that carries one message, then waits. Then the other four
     * open theirs and move [bytes] each: only this part is timed.
     */
    private suspend fun CoroutineScope.idleThenMove(
        a: TestRelayDevice,
        b: TestRelayDevice,
        bytes: Int,
    ): String {
        movedBytes = 0L
        val idleStarved = (0 until IDLE_ROOMS).count { index ->
            val (reader, writer) = TestRelayDevice.open(a.rooms[index], b.rooms[index])
            withTimeoutOrNull(IDLE_STARVED_AFTER) { pump(reader, writer, MESSAGE_SIZE) } == null
        }
        started = TimeSource.Monotonic.markNow()
        val active = (IDLE_ROOMS until a.rooms.size).map { index ->
            async { withTimeoutOrNull(STARVED_AFTER) { TestRelayDevice.open(a.rooms[index], b.rooms[index]) } }
        }.awaitAll()
        val done = active.map { pair ->
            async {
                pair ?: return@async false
                val (reader, writer) = pair
                withTimeoutOrNull(STARVED_AFTER) { pump(reader, writer, bytes) } != null
            }
        }.awaitAll()
        val finished = done.count { it }
        movedBytes = finished.toLong() * bytes
        return listOfNotNull(
            "$idleStarved of $IDLE_ROOMS idle streams could not carry their message within $IDLE_STARVED_AFTER"
                .takeIf { idleStarved > 0 },
            "${done.size - finished} of ${done.size} did not finish within $STARVED_AFTER"
                .takeIf { finished < done.size },
        ).joinToString("; ")
    }

    /** [writer] writes [bytes] in whole messages while [reader] reads them. */
    private suspend fun pump(
        reader: ByteStream,
        writer: ByteStream,
        bytes: Int,
    ) = coroutineScope {
        val messages = (bytes + MESSAGE_SIZE - 1) / MESSAGE_SIZE
        launch { repeat(messages) { writer.write(ByteArray(MESSAGE_SIZE)) } }
        repeat(messages) { checkNotNull(reader.read()) { "The stream closed" } }
    }

    private fun Number.grouped(): String = "%,d".format(this)

    private companion object {
        const val REPORT_PROPERTY = "keyguard.relay-forward.report"
        const val RTTS_PROPERTY = "keyguard.relay-forward.rtts"
        const val MIB_PROPERTY = "keyguard.relay-forward.mib"
        const val DEFAULT_RTTS = "20,100,300"
        const val DEFAULT_MIB = 4

        /** A whole session frame and its Noise tag, the largest message a session writes. */
        const val MESSAGE_SIZE = 32_768 + 16

        const val IDLE_ROOMS = 12

        const val KIB = 1024
        const val MIB = 1024 * 1024
        const val MILLIS_PER_SECOND = 1_000.0

        val JOIN_TIMEOUT = 15_000.milliseconds

        /** A stream that moves nothing for this long is starved. */
        val STARVED_AFTER = 30_000.milliseconds

        /** An idle stream whose one message takes this long is starved. */
        val IDLE_STARVED_AFTER = 5_000.milliseconds

        /** How often the held credit is sampled. */
        const val SAMPLE_MS = 10L

        /** A case that takes longer is cut short. */
        val CASE_TIMEOUT = 180_000.milliseconds
    }
}
