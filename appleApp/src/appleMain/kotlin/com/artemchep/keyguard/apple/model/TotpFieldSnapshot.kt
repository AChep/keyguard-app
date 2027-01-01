package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.usecase.GetTotpCodeWithOffset
import com.artemchep.keyguard.ui.totp.TotpCodeState
import com.artemchep.keyguard.ui.totp.totpCodeFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/**
 * The live state of a TOTP badge, computed by the shared [totpCodeFlow] and pushed every second, so the
 * Swift view only renders / animates it.
 *
 * [groups] is the code split into groups of code points (e.g. `[[1,2,3],[4,5,6]]`)
 * so the Swift view can draw the group separators and animate each digit. For a
 * time-based token [progress] is the fraction of the period remaining (1→0) and
 * [counterText] the whole seconds left; for a counter-based (HOTP) token [progress]
 * is 1 and [counterText] is the counter value.
 */
data class TotpFieldSnapshot(
    val groups: List<List<String>>,
    val codeRaw: String,
    val isLoading: Boolean,
    val isError: Boolean,
    val isTimeBased: Boolean,
    val counterText: String,
    val progress: Float,
) {
    companion object {
        val loading = TotpFieldSnapshot(
            groups = emptyList(),
            codeRaw = "",
            isLoading = true,
            isError = false,
            isTimeBased = false,
            counterText = "",
            progress = 1f,
        )
        val error = TotpFieldSnapshot(
            groups = emptyList(),
            codeRaw = "",
            isLoading = false,
            isError = true,
            isTimeBased = false,
            counterText = "",
            progress = 0f,
        )
    }
}

/** Starts with [TotpFieldSnapshot.loading] so downstream combines can emit before the first code arrives. */
internal fun totpBadgeFlow(
    getTotpCode: GetTotpCodeWithOffset,
    token: TotpToken,
): Flow<TotpFieldSnapshot> = totpCodeFlow(getTotpCode, token)
    .map { it.toFieldSnapshot() }
    .onStart { emit(TotpFieldSnapshot.loading) }

internal fun TotpCodeState.toFieldSnapshot(): TotpFieldSnapshot = when (this) {
    is TotpCodeState.Loading -> TotpFieldSnapshot.loading

    is TotpCodeState.Error -> TotpFieldSnapshot.error

    is TotpCodeState.Success -> {
        val groups = codes.map { group -> group.toList() }
        when (val counter = counter) {
            is TotpCodeState.Success.TimeBasedCounter -> TotpFieldSnapshot(
                groups = groups,
                codeRaw = codeRaw,
                isLoading = false,
                isError = false,
                isTimeBased = true,
                counterText = counter.time,
                progress = counter.progress,
            )

            is TotpCodeState.Success.IncrementBasedCounter -> TotpFieldSnapshot(
                groups = groups,
                codeRaw = codeRaw,
                isLoading = false,
                isError = false,
                isTimeBased = false,
                counterText = counter.counter,
                progress = 1f,
            )
        }
    }
}
