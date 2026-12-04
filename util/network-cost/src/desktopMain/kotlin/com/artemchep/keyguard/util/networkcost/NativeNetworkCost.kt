package com.artemchep.keyguard.util.networkcost

import com.artemchep.keyguard.util.ffi.JniLibrary

private const val ABI_VERSION = 1

/** `waitChange` returns this once closed; pass it as `last` for no cost yet. */
internal const val NETWORK_COST_NONE = -1

private const val COST_UNMETERED = 1
private const val COST_METERED = 2

internal fun networkCostOf(code: Int): NetworkCost = when (code) {
    COST_UNMETERED -> NetworkCost.UNMETERED
    COST_METERED -> NetworkCost.METERED
    else -> NetworkCost.UNKNOWN
}

/** A blocking native monitor, behind an interface so tests need no native library. */
internal interface NetworkCostBridge {
    /**
     * Starts a monitor and returns its handle, or 0 when the library can't load or the
     * monitor can't start. Blocks for a few seconds at most.
     */
    fun open(): Long

    /**
     * Returns the cost code as soon as it differs from [last], or at once for
     * [NETWORK_COST_NONE]. After [timeoutMillis] without a change, asks the operating
     * system again and returns that answer. Returns [NETWORK_COST_NONE] once closed.
     */
    fun waitChange(handle: Long, last: Int, timeoutMillis: Long): Int

    /**
     * Stops the monitor and releases the handle. A blocked wait returns
     * [NETWORK_COST_NONE] at once; later calls with the handle find nothing.
     */
    fun close(handle: Long)
}

internal object NativeNetworkCost : NetworkCostBridge {
    private val library = JniLibrary(
        name = "keyguard_network_cost_jni",
        pathProperty = "keyguard.nativeNetworkCost.libraryPath",
        unavailable = { cause ->
            IllegalStateException("Native network cost library unavailable", cause)
        },
        verify = {
            check(NativeNetworkCostJni.abiVersion() == ABI_VERSION) {
                "Unsupported network cost ABI"
            }
        },
    )

    override fun open(): Long {
        val loaded = runCatching { library.ensureLoaded() }.isSuccess
        if (!loaded) return 0L
        return NativeNetworkCostJni.open()
    }

    override fun waitChange(handle: Long, last: Int, timeoutMillis: Long): Int =
        NativeNetworkCostJni.waitChange(handle, last, timeoutMillis)

    override fun close(handle: Long) = NativeNetworkCostJni.close(handle)
}
