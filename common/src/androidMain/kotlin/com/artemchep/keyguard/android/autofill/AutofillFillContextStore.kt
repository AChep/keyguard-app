package com.artemchep.keyguard.android.autofill

import android.os.SystemClock
import android.view.autofill.AutofillId
import com.artemchep.keyguard.common.model.AutofillFormKind
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What autofill saw in one fill request: the app, the website and the
 * ids of the fields. Never holds the values of the fields.
 */
data class AutofillFillContext(
    val applicationId: String?,
    val webDomain: String?,
    val webScheme: String?,
    val webView: Boolean?,
    /** The field the user is in, on Android 10 and newer. */
    val focusedId: AutofillId?,
    /**
     * The ids of the parsed fields, as the request has them. Empty if
     * autofill found no fields to fill.
     */
    val fieldIds: Set<AutofillId>,
    /**
     * When the request arrived, before it was parsed, in
     * [SystemClock.elapsedRealtime] milliseconds.
     */
    val receivedAtElapsedMs: Long,
    val formKind: AutofillFormKind = AutofillFormKind.Unknown,
)

/**
 * The latest fill requests, newest first, kept in memory so that the fill
 * keyboard can tell which app or website its field belongs to.
 */
class AutofillFillContextStore(
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    companion object {
        const val MAX_COUNT = 8

        val MAX_AGE = 5.minutes
    }

    private val sink = MutableStateFlow<List<AutofillFillContext>>(emptyList())

    val contexts: StateFlow<List<AutofillFillContext>> = sink.asStateFlow()

    /**
     * Adds the [context] as the newest one, and drops the contexts older
     * than [MAX_AGE] and the ones over [MAX_COUNT].
     */
    fun record(context: AutofillFillContext) {
        val minReceivedAt = now() - MAX_AGE.inWholeMilliseconds
        sink.update { contexts ->
            val recent = contexts
                .filter { it.receivedAtElapsedMs >= minReceivedAt }
            (listOf(context) + recent)
                .take(MAX_COUNT)
        }
    }
}
