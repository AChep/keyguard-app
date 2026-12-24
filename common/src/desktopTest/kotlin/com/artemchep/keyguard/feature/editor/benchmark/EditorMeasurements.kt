package com.artemchep.keyguard.feature.editor.benchmark

import com.sun.management.ThreadMXBean
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.ceil

/**
 * Wall time and allocations on the driver thread, including immediate coroutine work
 * drained by runCurrent. No virtual time, fixture setup or GC requests in the samples.
 */
internal class EditorMeasurements {
    private val warmup = Integer.getInteger("keyguard.editor.benchmark.warmup", 30)
    private val samples = Integer.getInteger("keyguard.editor.benchmark.samples", 150)
    private val allocations = (ManagementFactory.getThreadMXBean() as? ThreadMXBean)
        ?.takeIf { it.isThreadAllocatedMemorySupported }
        ?.apply { isThreadAllocatedMemoryEnabled = true }
    private val report = File(checkNotNull(System.getProperty("keyguard.editor.benchmark.output")))

    init {
        require(samples > 0 && warmup >= 0)
        if (!report.exists()) {
            report.writeText("case,size,samples,p50_ns,p95_ns,p99_ns,p50_alloc_bytes,p95_alloc_bytes,p99_alloc_bytes\n")
        }
    }

    suspend fun measure(
        name: String,
        size: Int,
        before: suspend (Int) -> Unit = {},
        after: suspend (Int) -> Unit = {},
        operation: suspend (Int) -> Unit,
    ) {
        val time = LongArray(samples)
        val bytes = LongArray(samples)
        val thread = Thread.currentThread()
        repeat(warmup + samples) { index ->
            before(index)
            val mark = allocations?.currentThreadAllocatedBytes ?: 0L
            val start = System.nanoTime()
            operation(index)
            val elapsed = System.nanoTime() - start
            val allocated = (allocations?.currentThreadAllocatedBytes ?: 0L) - mark
            check(thread === Thread.currentThread())
            if (index >= warmup) {
                time[index - warmup] = elapsed
                bytes[index - warmup] = allocated
            }
            after(index)
        }
        val sizes = if (allocations == null) ",," else percentiles(bytes)
        val row = "$name,$size,$samples,${percentiles(time)},$sizes"
        report.appendText("$row\n")
        println(row)
    }

    private fun percentiles(values: LongArray): String {
        values.sort()
        return listOf(50, 95, 99).joinToString(",") { p ->
            values[ceil(values.size * p / 100.0).toInt() - 1].toString()
        }
    }
}
