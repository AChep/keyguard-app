package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Progress belongs to the visible attachment. Actions and status transitions stay in the detail. */
class AttachmentProgressSource internal constructor(
    private val scope: CoroutineScope,
    private val item: AttachmentItem,
) {
    internal fun updates() = combine(
        item.statusState,
        item.offlineState ?: flowOf(null),
    ) { status, saved ->
        status.toFieldSnapshot().copy(offline = saved?.toSnapshotOrNull())
    }.distinctUntilChanged()

    fun observe(onChange: (AttachmentFieldSnapshot) -> Unit): KeyguardCancellable =
        KeyguardCancellable(scope.launch { updates().collectOnMain { onChange(it) } })
}
