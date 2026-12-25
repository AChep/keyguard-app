package com.artemchep.keyguard.provider.nativeaccount.history

import java.lang.management.ManagementFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * TEST ONLY: what one measured operation cost.
 *
 * @property time how long it took, less the pauses of the collections [NativeHistoryMeter] ran
 * meanwhile to sample the heap.
 * @property allocated the bytes every thread allocated on the heap meanwhile.
 * @property peakLive the most heap in use after a full collection run meanwhile, every
 * [NativeHistoryMeter.SAMPLE_MILLIS] or so, above the heap in use after a full collection before
 * it: the live data at its peak, as sampled; null where it ended before the first sample.
 * @property retained the heap in use after a full collection once it returned, its result still
 * held, above the same base; null where not asked for.
 */
internal class Measured<T>(
    val value: T,
    val time: Duration,
    val allocated: Long,
    val peakLive: Long?,
    val retained: Long?,
)

/**
 * TEST ONLY: the time, allocations and heap of an operation on the JVM: the threads' allocated
 * bytes (`com.sun.management.ThreadMXBean`), and the heap after full collections
 * (`MemoryMXBean`), before, during and after it. During it, a thread of its own runs a full
 * collection now and then and keeps the most heap in use after one: what was live then. The
 * collections stop the operation's threads; their pauses are taken out of its time.
 */
@Suppress("ExplicitGarbageCollectionCall") // The live heap is read after full collections.
internal object NativeHistoryMeter {
    private val memory = ManagementFactory.getMemoryMXBean()
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    init {
        threads.isThreadAllocatedMemoryEnabled = true
    }

    /** The heap in use after full collections: the live data, about. */
    fun usedAfterGc(): Long {
        repeat(GC_ROUNDS) {
            System.gc()
            Thread.sleep(GC_PAUSE_MILLIS)
        }
        return memory.heapMemoryUsage.used
    }

    /** The bytes every thread allocated on the heap so far. */
    fun allocated(): Long = threads.totalThreadAllocatedBytes

    /** The most heap the JVM may use. */
    val maxHeap: Long get() = memory.heapMemoryUsage.max

    /**
     * Runs [block] and measures it, see [Measured]; with [retain], the heap its result keeps once
     * it returned; with [warm], after running it once unmeasured, so that the code it runs is
     * compiled: only for a block that may run twice.
     */
    fun <T> measure(
        retain: Boolean = false,
        warm: Boolean = false,
        block: () -> T,
    ): Measured<T> {
        if (warm) block()
        val base = usedAfterGc()
        val sampler = LiveSampler().also { it.start() }
        val allocated = allocated()
        val mark = TimeSource.Monotonic.markNow()
        val value = try {
            block()
        } finally {
            sampler.finish()
        }
        val time = (mark.elapsedNow() - sampler.paused).coerceAtLeast(Duration.ZERO)
        val spent = allocated() - allocated
        val live = sampler.peak.takeIf { it >= 0 }?.let { it - base }
        val retained = if (retain) usedAfterGc() - base else null
        return Measured(value, time, spent, live, retained)
    }

    /**
     * Runs a full collection every [SAMPLE_MILLIS], or twice as long as the last one took,
     * until [finish]: the most heap in use after one ([peak]) and the time they took ([paused]).
     */
    private class LiveSampler : Thread("native-history-live-sampler") {
        @Volatile
        private var running = true

        @Volatile
        var peak: Long = -1L
            private set

        @Volatile
        var paused: Duration = Duration.ZERO
            private set

        init {
            isDaemon = true
        }

        override fun run() {
            var wait = SAMPLE_MILLIS
            while (pause(wait)) {
                val mark = TimeSource.Monotonic.markNow()
                System.gc()
                val took = mark.elapsedNow()
                paused += took
                peak = maxOf(peak, memory.heapMemoryUsage.used)
                wait = maxOf(SAMPLE_MILLIS, took.inWholeMilliseconds * 2)
            }
        }

        /** Waits [millis]; `false` where it was told to [finish] meanwhile. */
        private fun pause(millis: Long): Boolean = try {
            sleep(millis)
            running
        } catch (_: InterruptedException) {
            false
        }

        /** Stops it, waiting for a collection under way. */
        fun finish() {
            running = false
            interrupt()
            join()
        }
    }

    /** How often, at least, the heap is sampled while an operation runs. */
    val SAMPLE_INTERVAL = SAMPLE_MILLIS.milliseconds

    private const val SAMPLE_MILLIS = 200L
    private const val GC_ROUNDS = 2
    private const val GC_PAUSE_MILLIS = 100L
}
