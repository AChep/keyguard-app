package com.artemchep.keyguard.util.networkcost

// JNI exports are pinned to this object and package. Moving it requires changing the Rust ABI.
internal object NativeNetworkCostJni {
    external fun abiVersion(): Int

    /** Returns a handle, or 0 when the monitor can't start. Blocks for a few seconds at most. */
    external fun open(): Long

    /** 0 unknown, 1 unmetered, 2 metered, -1 once closed. [last] is -1 for none. */
    external fun waitChange(handle: Long, last: Int, timeoutMillis: Long): Int

    external fun close(handle: Long)
}
