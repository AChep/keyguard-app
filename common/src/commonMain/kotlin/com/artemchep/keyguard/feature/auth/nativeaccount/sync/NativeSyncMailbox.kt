package com.artemchep.keyguard.feature.auth.nativeaccount.sync

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDevicesState
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeFetchEnd
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxStatus
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncSnapshot
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.native_sync_mailbox_failed
import com.artemchep.keyguard.res.native_sync_mailbox_failed_plural
import com.artemchep.keyguard.res.native_sync_mailbox_incomplete
import com.artemchep.keyguard.res.native_sync_mailbox_limited
import com.artemchep.keyguard.res.native_sync_mailbox_not_yet
import com.artemchep.keyguard.res.native_sync_mailbox_nothing
import com.artemchep.keyguard.res.native_sync_mailbox_refused_plural
import com.artemchep.keyguard.res.native_sync_mailbox_remaining_plural
import com.artemchep.keyguard.res.native_sync_mailbox_retry
import com.artemchep.keyguard.res.native_sync_mailbox_retry_until
import com.artemchep.keyguard.res.native_sync_mailbox_taken_plural
import com.artemchep.keyguard.res.native_sync_mailbox_ticket
import com.artemchep.keyguard.res.native_sync_mailbox_unsupported
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Show the last check, or an empty state only while a link can check the mailbox. */
internal suspend fun RememberStateFlowScope.nativeSyncMailbox(
    snapshot: NativeSyncSnapshot,
    dates: DateFormatter,
): NativeAccountSyncState.Mailbox? {
    val check = snapshot.mailbox
    if (check == null && (!snapshot.running || snapshot.relay == null)) return null
    val round = check?.round
    val end = check?.end
    val taken = round?.taken?.takeIf { end == NativeFetchEnd.Done && it > 0 }
    val retryAt = check?.retryAt()
    val title = when {
        retryAt != null -> translate(
            Res.string.native_sync_mailbox_retry_until,
            dates.formatDateTimeWithSeconds(retryAt),
        )

        end == NativeFetchEnd.Failed && check.incomplete ->
            translate(Res.string.native_sync_mailbox_incomplete)

        taken != null -> translate(Res.plurals.native_sync_mailbox_taken_plural, taken, taken)

        else -> translate(end.mailboxTitle)
    }
    val extras = mailboxDetails(snapshot, includeTaken = taken == null)
    return NativeAccountSyncState.Mailbox(
        health = end.mailboxHealth(incomplete = check?.incomplete == true),
        title = title,
        text = extras.takeIf { it.isNotEmpty() }?.joinToString(translate(Res.string.generic_list_separator)),
        at = check?.at,
    )
}

// Report the relay's request for this check, never a prediction of the next poll.
private fun NativeMailboxStatus.retryAt(): Instant? = round?.retryAfterSeconds
    ?.takeIf { end == NativeFetchEnd.RetryLater && it > 0 }
    ?.let { at + it.seconds }
    ?.takeIf { it < Instant.DISTANT_FUTURE }

private suspend fun RememberStateFlowScope.mailboxDetails(
    snapshot: NativeSyncSnapshot,
    includeTaken: Boolean,
): List<String> {
    val round = snapshot.mailbox?.round
    return listOfNotNull(
        if (snapshot.mailboxLimited) translate(Res.string.native_sync_mailbox_limited) else null,
        round?.taken?.takeIf { includeTaken && it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_taken_plural, it, it) },
        round?.failed?.takeIf { it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_failed_plural, it, it) },
        round?.refused?.takeIf { it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_refused_plural, it, it) },
        round?.left?.takeIf { it > 0 }
            ?.let { translate(Res.plurals.native_sync_mailbox_remaining_plural, it, it) },
    )
}

/** Unfinished work is reported separately from a failed mailbox check. */
private fun NativeFetchEnd?.mailboxHealth(incomplete: Boolean): KeyguardDevicesState.Health = when (this) {
    NativeFetchEnd.Done -> KeyguardDevicesState.Health.OK
    NativeFetchEnd.NoAccount -> KeyguardDevicesState.Health.ERROR
    NativeFetchEnd.Failed -> if (incomplete) KeyguardDevicesState.Health.NEUTRAL else KeyguardDevicesState.Health.ERROR
    else -> KeyguardDevicesState.Health.NEUTRAL
}

/** Default label when the check has no more specific result. */
private val NativeFetchEnd?.mailboxTitle: StringResource
    get() = when (this) {
        NativeFetchEnd.Done -> Res.string.native_sync_mailbox_nothing

        NativeFetchEnd.RetryLater -> Res.string.native_sync_mailbox_retry

        NativeFetchEnd.TicketRequired -> Res.string.native_sync_mailbox_ticket

        NativeFetchEnd.Unsupported -> Res.string.native_sync_mailbox_unsupported

        NativeFetchEnd.NoAccount,
        NativeFetchEnd.Failed,
        -> Res.string.native_sync_mailbox_failed

        null -> Res.string.native_sync_mailbox_not_yet
    }
