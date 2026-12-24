package com.artemchep.keyguard.feature.send.add

import kotlin.time.Duration

private const val DURATION_INFINITE_MILLISECONDS = Long.MAX_VALUE

internal fun encodeDurationForPersistedState(duration: Duration?): Long? = when (duration) {
    null -> null
    Duration.INFINITE -> DURATION_INFINITE_MILLISECONDS
    else -> duration.inWholeMilliseconds
}

internal fun decodeDurationFromPersistedState(duration: Long?): Duration? = when (duration) {
    null -> null
    DURATION_INFINITE_MILLISECONDS -> Duration.INFINITE
    else -> with(Duration) { duration.milliseconds }
}
