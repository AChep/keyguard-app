package com.artemchep.keyguard.util.networkcost

/** Whether data on the default network costs money or counts against a cap. */
enum class NetworkCost {
    /** Data is free to use. */
    UNMETERED,

    /** Data is limited or charged. */
    METERED,

    /** The operating system can't tell, or there is no network. */
    UNKNOWN,
}
