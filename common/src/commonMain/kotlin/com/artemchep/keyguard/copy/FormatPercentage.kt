package com.artemchep.keyguard.copy

internal const val PERCENT_SCALE = 100.0

/** Format a whole percentage (0 to 100) in the current locale. */
internal expect fun formatPercentage(percent: Int): String
