package com.artemchep.keyguard.ui.time

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import com.artemchep.keyguard.common.util.flowOfTime
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import kotlin.time.Clock
import kotlin.time.Instant
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration

@Composable
fun rememberLocalizedRelativeTime(
    instant: Instant,
): String = localizedRelativeTime(rememberPastTime(instant) ?: RelativeTime.JustNow)

/**
 * Returns [format] with the time since [instant] in it, for example "Checked 5m ago"; [justNow]
 * while that is under a minute, for example "Checked just now", where "now" alone would not read.
 */
@Composable
fun rememberLocalizedRelativeTime(
    instant: Instant,
    format: StringResource,
    justNow: StringResource,
): String = rememberLocalizedPastTime(instant, format, justNow) ?: stringResource(justNow)

/** A future receipt (for example after a clock correction) has no elapsed time to show yet. */
@Composable
internal fun rememberLocalizedPastTime(
    instant: Instant,
    format: StringResource,
    justNow: StringResource,
): String? = when (val value = rememberPastTime(instant)) {
    null -> null
    is RelativeTime.JustNow -> stringResource(justNow)
    is RelativeTime.Ago -> stringResource(format, localizedRelativeTime(value))
}

private val LocalRelativeClock = staticCompositionLocalOf<State<Instant>?> { null }

@Composable
internal fun SharedRelativeTimeClock(content: @Composable () -> Unit) {
    val now = remember { flowOfTime() }.collectAsState(initial = Clock.System.now())
    CompositionLocalProvider(LocalRelativeClock provides now, content = content)
}

@Composable
private fun rememberPastTime(instant: Instant): RelativeTime? {
    val now = LocalRelativeClock.current ?: remember { flowOfTime() }.collectAsState(initial = Clock.System.now())
    return remember(instant, now) {
        derivedStateOf(structuralEqualityPolicy()) {
            val current = now.value
            if (instant <= current) RelativeTime.ofNow(instant = instant, now = current) else null
        }
    }.value
}

@Composable
private fun localizedRelativeTime(
    value: RelativeTime,
): String {
    return when (value) {
        is RelativeTime.JustNow -> {
            stringResource(Res.string.relative_time_just_now_short)
        }

        is RelativeTime.Ago -> {
            val n = value.value.toString()
            when (value.unit) {
                RelativeTime.TimeUnit.MINUTE -> stringResource(
                    Res.string.relative_time_minute_short,
                    n,
                )
                RelativeTime.TimeUnit.HOUR -> stringResource(
                    Res.string.relative_time_hour_short,
                    n,
                )
                RelativeTime.TimeUnit.DAY -> stringResource(
                    Res.string.relative_time_day_short,
                    n,
                )
                RelativeTime.TimeUnit.WEEK -> stringResource(
                    Res.string.relative_time_week_short,
                    n,
                )
            }
        }
    }
}

private sealed interface RelativeTime {
    companion object {
        fun ofNow(
            instant: Instant,
            now: Instant = Clock.System.now(),
        ): RelativeTime {
            return (now - instant).toRelativeTime()
        }
    }

    enum class TimeUnit {
        MINUTE,
        HOUR,
        DAY,
        WEEK,
    }

    @Immutable
    data object JustNow : RelativeTime

    @Immutable
    data class Ago(
        val unit: TimeUnit,
        val value: Long,
    ) : RelativeTime
}

private fun Duration.toRelativeTime(): RelativeTime {
    val days = inWholeDays
    if (days > 0) {
        if (days >= 7) {
            val weeks = days / 7
            return RelativeTime.Ago(
                unit = RelativeTime.TimeUnit.WEEK,
                value = weeks,
            )
        }

        return RelativeTime.Ago(
            unit = RelativeTime.TimeUnit.DAY,
            value = days,
        )
    }
    val hours = inWholeHours
    if (hours > 0) {
        return RelativeTime.Ago(
            unit = RelativeTime.TimeUnit.HOUR,
            value = hours,
        )
    }
    val minutes = inWholeMinutes
    if (minutes > 0) {
        return RelativeTime.Ago(
            unit = RelativeTime.TimeUnit.MINUTE,
            value = minutes,
        )
    }

    return RelativeTime.JustNow
}
