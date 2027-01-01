package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalInspectionMode
import com.artemchep.keyguard.common.exception.PasswordMismatchException
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.applink.AppLinkConnectionRoute
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.auth.keyguard.pairing.keyguardPlatformIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultState.Signal
import com.artemchep.keyguard.feature.auth.nativeaccount.LinkedVaultState.Status
import com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.bitwarden.mapper.labelRes
import com.artemchep.keyguard.provider.keyguard.transport.KeyguardRelayDefaults
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationOverview
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationRecord
import com.artemchep.keyguard.provider.nativeaccount.pairing.InvitationSource
import com.artemchep.keyguard.provider.nativeaccount.pairing.LinkedVaultInvitations
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeRelayTokenReason
import com.artemchep.keyguard.provider.nativeaccount.pairing.VaultDestination
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_link_device_fingerprint
import com.artemchep.keyguard.res.app_link_device_last_seen_at
import com.artemchep.keyguard.res.continue_
import com.artemchep.keyguard.res.days_plural
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.error_linked_vault_delivery_failed
import com.artemchep.keyguard.res.error_linked_vault_rejected
import com.artemchep.keyguard.res.error_native_pair_account_unavailable
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.hours_plural
import com.artemchep.keyguard.res.linked_vault_expiry
import com.artemchep.keyguard.res.linked_vault_expiry_soon
import com.artemchep.keyguard.res.linked_vault_receive_accept_action
import com.artemchep.keyguard.res.linked_vault_receive_access_warning
import com.artemchep.keyguard.res.linked_vault_receive_confirm_text
import com.artemchep.keyguard.res.linked_vault_receive_confirm_title
import com.artemchep.keyguard.res.linked_vault_receive_decline_action
import com.artemchep.keyguard.res.linked_vault_receive_decline_warning
import com.artemchep.keyguard.res.linked_vault_receive_from
import com.artemchep.keyguard.res.linked_vault_refresh_requested
import com.artemchep.keyguard.res.linked_vault_relay_label
import com.artemchep.keyguard.res.linked_vault_relay_settings
import com.artemchep.keyguard.res.linked_vault_send_access_warning
import com.artemchep.keyguard.res.linked_vault_send_action
import com.artemchep.keyguard.res.linked_vault_send_again_action
import com.artemchep.keyguard.res.linked_vault_send_confirm_text
import com.artemchep.keyguard.res.linked_vault_send_confirm_title
import com.artemchep.keyguard.res.linked_vault_send_withdraw_action
import com.artemchep.keyguard.res.linked_vault_send_withdraw_warning
import com.artemchep.keyguard.res.linked_vault_setup_mac_hint
import com.artemchep.keyguard.res.linked_vault_setup_password_hint
import com.artemchep.keyguard.res.linked_vault_setup_preparing
import com.artemchep.keyguard.res.linked_vault_setup_relay_storage
import com.artemchep.keyguard.res.linked_vault_setup_remote
import com.artemchep.keyguard.res.linked_vault_setup_required_remote
import com.artemchep.keyguard.res.linked_vault_setup_unsupported
import com.artemchep.keyguard.res.linked_vault_status_already_added
import com.artemchep.keyguard.res.linked_vault_status_already_added_hint
import com.artemchep.keyguard.res.linked_vault_status_already_here
import com.artemchep.keyguard.res.linked_vault_status_busy
import com.artemchep.keyguard.res.linked_vault_status_clock_skew
import com.artemchep.keyguard.res.linked_vault_status_declined
import com.artemchep.keyguard.res.linked_vault_status_expired
import com.artemchep.keyguard.res.linked_vault_status_missed
import com.artemchep.keyguard.res.linked_vault_status_offline
import com.artemchep.keyguard.res.linked_vault_status_ready
import com.artemchep.keyguard.res.linked_vault_status_sending
import com.artemchep.keyguard.res.linked_vault_status_sending_hint
import com.artemchep.keyguard.res.linked_vault_status_sent
import com.artemchep.keyguard.res.linked_vault_status_sent_hint
import com.artemchep.keyguard.res.linked_vault_status_sent_no_storage_hint
import com.artemchep.keyguard.res.linked_vault_status_withdrawn
import com.artemchep.keyguard.res.minutes_plural
import com.artemchep.keyguard.res.native_devices_title
import com.artemchep.keyguard.res.pref_item_app_link_title
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import org.koin.compose.currentKoinScope
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

@Composable
internal fun linkedVaultOverview(): InvitationOverview? {
    if (LocalInspectionMode.current) return null
    val invitations = currentKoinScope().get<LinkedVaultInvitations>()
    val overview by invitations.overview().collectAsState(initial = null)
    return overview
}

@Composable
internal fun produceLinkedVaultState(accountId: String?): Loadable<LinkedVaultState> = with(currentKoinScope()) {
    val invitations = get<LinkedVaultInvitations>()
    val dialogs = get<ConfirmationRouteFactory>()
    val approvals = get<NativeApprovalStoreManager>()
    val password = get<ConfirmAccessByPasswordUseCase>()
    val dates = get<DateFormatter>()
    produceScreenState(
        key = "linked_vault",
        initial = Loadable.Loading,
        args = arrayOf(accountId, invitations),
    ) {
        val actions = LinkedVaultStateProducer(this, invitations, dialogs, approvals, password, dates)
        invitations.refresh()
        val overview = invitations.overview(accountId)
        val refresh = onClick {
            invitations.refresh()
            message(ToastMessage(title = translate(Res.string.linked_vault_refresh_requested)))
        }
        val codeActions = accountId?.let(::pairingCodeActions) ?: persistentListOf()
        val enable = invitationSetup(invitations, dialogs, password, actions.executor)
        combine(overview, actions.executor.isExecutingFlow) { snapshot, busy ->
            val peers = snapshot.peers
            val visible = when {
                accountId != null -> peers
                snapshot.hasPending -> peers.filter { it.enabled && it.incoming != null }
                snapshot.firstSync != null -> peers.filter { it.missed }
                else -> peers
            }
            val rows = visible.map { actions.row(accountId, it) }
            val state = LinkedVaultState(
                rows = rows,
                hasPending = snapshot.hasPending,
                firstSyncs = snapshot.firstSyncs,
                busy = busy,
                codeActions = codeActions,
                onEnable = enable.takeIf { accountId == null && peers.any { it.needsSetup } },
                receiving = if (accountId == null) snapshot.inboxStatus() else null,
                onRefresh = refresh.takeIf { peers.any { it.ready && !it.unsupported } },
            )
            Loadable.Ok(state)
        }
    }
}

private class LinkedVaultStateProducer(
    private val scope: RememberStateFlowScope,
    private val invitations: LinkedVaultInvitations,
    private val dialogs: ConfirmationRouteFactory,
    private val approvals: NativeApprovalStoreManager,
    private val password: ConfirmAccessByPasswordUseCase,
    private val dates: DateFormatter,
) {
    val executor = scope.screenExecutor()

    // Do not ask for approval or a password for an action we already know
    // is unavailable. Actual send and accept recheck after the dialog.
    private fun withEligibility(
        peer: VaultDestination,
        relay: String?,
        adding: Boolean,
        block: suspend () -> Unit,
    ): () -> Unit = {
        executor.execute(
            ioEffect {
                invitations.checkEligibility(relay, adding, peer.linkRelay)
                block()
            },
        )
    }

    private fun send(
        source: InvitationSource,
        peer: VaultDestination,
    ) = withEligibility(peer, source.relay, adding = false) {
        val name = source.name.ifBlank { scope.translate(source.type.labelRes) }
        val title = scope.translate(Res.string.linked_vault_send_confirm_text, peer.label, name)
        val fingerprint = scope.fingerprintText(peer.fingerprint)
        val deadline = peer.expiresAt(Clock.System.now().toEpochMilliseconds()) ?: return@withEligibility
        val review = ConfirmationRoute.Args(
            title = scope.translate(Res.string.linked_vault_send_confirm_title),
            icon = icon(keyguardPlatformIcon(peer.platform)),
            message = listOf(
                title,
                scope.translate(Res.string.linked_vault_send_access_warning, peer.label),
                "",
                fingerprint,
                scope.relayText(source.relay),
                scope.countdown(dates, deadline).first().label,
            ).joinToString("\n"),
            confirmLabel = scope.translate(Res.string.continue_),
        )
        if (scope.awaitConfirmation(dialogs, review) !is ConfirmationResult.Confirm) return@withEligibility
        val action = NativeSigningAction.Pair()
        var error: String? = null
        while (true) {
            scope.ensureScreenOpen()
            val approval = scope.requestNativeApproval(
                source.id,
                approvals,
                dialogs,
                title,
                action,
                icon(keyguardPlatformIcon(peer.platform)),
                fingerprint,
                passwordError = error,
                confirmLabel = scope.translate(Res.string.linked_vault_send_action),
            ) ?: return@withEligibility
            try {
                invitations.send(peer, action, approval)
                return@withEligibility
            } catch (_: PasswordMismatchException) {
                error = scope.translate(Res.string.error_incorrect_password)
            }
        }
    }

    private fun accept(peer: VaultDestination) =
        withEligibility(peer, peer.pending?.header?.relay, adding = peer.reconnectId == null) {
            val header = requireNotNull(peer.pending).header
            val name = header.name.ifBlank { scope.translate(header.type.labelRes) }
            val token = if (peer.needsRelayToken) {
                val relay = requireNotNull(header.relay)
                scope.requestNativeRelayToken(dialogs, relay, NativeRelayTokenReason.OPTIONAL)
                    ?: return@withEligibility
            } else {
                null
            }
            val secret = scope.awaitKeyguardAuthorityPassword(
                dialogs,
                password,
                icon = icon(keyguardPlatformIcon(peer.platform)),
                confirmLabel = scope.translate(Res.string.linked_vault_receive_accept_action),
                actionTitle = scope.translate(Res.string.linked_vault_receive_confirm_title),
                message = buildList {
                    add(scope.translate(Res.string.linked_vault_receive_confirm_text, name, peer.label))
                    add(scope.translate(Res.string.linked_vault_receive_access_warning))
                    if (!header.storage) add(scope.translate(firstSyncGuidance(false), peer.label))
                    add("")
                    add(scope.fingerprintText(peer.fingerprint))
                    add(scope.relayText(header.relay))
                }.joinToString("\n"),
            ) ?: return@withEligibility
            // Keep the inbox open until the user leaves. Its progress row tracks the
            // persisted reply through relay confirmation, including across restarts.
            invitations.accept(peer, secret, token?.ifEmpty { null })
        }

    private fun confirmRemoval(
        peer: VaultDestination,
        decline: Boolean,
    ) = scope.onClick {
        val label = if (decline) {
            scope.translate(Res.string.linked_vault_receive_decline_action)
        } else {
            scope.translate(Res.string.linked_vault_send_withdraw_action)
        }
        val warning = if (decline) {
            val header = requireNotNull(peer.pending).header
            val name = header.name.ifBlank { scope.translate(header.type.labelRes) }
            scope.translate(Res.string.linked_vault_receive_decline_warning, name, peer.label)
        } else {
            scope.translate(Res.string.linked_vault_send_withdraw_warning, peer.label)
        }
        val review = ConfirmationRoute.Args(
            title = label,
            icon = icon(keyguardPlatformIcon(peer.platform)),
            subtitle = peer.label,
            confirmLabel = label,
            message = warning,
        )
        if (scope.awaitConfirmation(dialogs, review) is ConfirmationResult.Confirm) {
            executor.execute(
                ioEffect {
                    if (decline) invitations.decline(peer) else invitations.withdraw(peer)
                },
            )
        }
    }

    suspend fun row(
        accountId: String?,
        peer: VaultDestination,
    ): LinkedVaultState.Row {
        val grant = if (accountId == null) peer.incoming else peer.sent.takeIf { peer.ownGrant }
        val header = grant?.header
        val type = header?.let { scope.translate(it.type.labelRes) }
        val name = header?.name?.takeIf { it.isNotBlank() }
        val subtitle = when {
            type == null -> null
            accountId == null -> scope.translate(Res.string.linked_vault_receive_from, type, peer.label)
            name != null -> scope.translate(Res.string.generic_detail_pair, name, type)
            else -> type
        }
        return LinkedVaultState.Row(
            title = if (accountId == null && type != null) name ?: type else peer.label,
            subtitle = subtitle,
            device = peer.label,
            platform = peer.platform,
            fingerprint = peer.fingerprint,
            lastSeen = peer.lastSeen?.takeIf { header == null }?.let {
                val time = dates.formatDateTime(Instant.fromEpochMilliseconds(it))
                scope.translate(Res.string.app_link_device_last_seen_at, time)
            },
            expiry = header?.let { scope.countdown(dates, it.expires) },
            status = peer.status(accountId),
            action = action(accountId, peer),
            onDecline = if (accountId == null) declineAction(peer) else null,
        )
    }

    private fun declineAction(peer: VaultDestination): (() -> Unit)? {
        if (peer.pending == null || !peer.enabled) return null
        return confirmRemoval(peer, decline = true)
    }

    private fun action(
        accountId: String?,
        peer: VaultDestination,
    ): LinkedVaultState.Action? = when {
        peer.unsupported -> null

        peer.alreadyAdded && accountId != null -> LinkedVaultState.Action(
            Res.string.native_devices_title,
            secondary = true,
            onClick = { scope.navigate(NavigationIntent.NavigateToRoute(NativeAccountDevicesRoute(accountId))) },
        )

        !peer.enabled || peer.status(accountId)?.signal == Signal.Offline -> LinkedVaultState.Action(
            Res.string.linked_vault_relay_settings,
            secondary = true,
            onClick = { scope.navigate(NavigationIntent.NavigateToRoute(AppLinkConnectionRoute)) },
        )

        accountId == null -> incomingAction(peer)

        peer.sent != null -> if (peer.ownGrant) {
            LinkedVaultState.Action(
                Res.string.linked_vault_send_withdraw_action,
                secondary = true,
                onClick = confirmRemoval(peer, decline = false),
            )
        } else {
            null
        }

        peer.expires == null || peer.source == null || peer.source.refusal != null -> null

        else -> {
            val label = if (peer.result == null) {
                Res.string.linked_vault_send_action
            } else {
                Res.string.linked_vault_send_again_action
            }
            LinkedVaultState.Action(label, onClick = send(peer.source, peer))
        }
    }

    private fun incomingAction(peer: VaultDestination) = if (peer.ready && peer.pending != null && !peer.held) {
        LinkedVaultState.Action(Res.string.linked_vault_receive_accept_action, onClick = accept(peer))
    } else {
        null
    }
}

internal val invitationOfflineStatus = Status(
    TextHolder.Formatted(Res.string.linked_vault_status_offline, Res.string.pref_item_app_link_title.wrap()),
    Signal.Offline,
)

// Keep setup accessible for other peers while an accepted vault is waiting for its first sync.
internal fun InvitationOverview.inboxStatus(): Status? {
    if (hasPending) return null
    val supported = peers.filter { it.enabled && !it.unsupported }
    return when {
        supported.isEmpty() -> null
        supported.any { it.needsSetup } -> Status(Res.string.linked_vault_setup_password_hint, Signal.Info)
        firstSync != null -> null
        supported.none { it.ready } -> invitationOfflineStatus
        supported.any { !it.confirmed } -> Status(Res.string.linked_vault_setup_preparing, Signal.Waiting)
        else -> Status(Res.string.linked_vault_status_ready, Signal.Ready)
    }
}

internal fun VaultDestination.status(accountId: String?): Status? = when {
    unsupported -> Status(Res.string.linked_vault_setup_unsupported, Signal.Info)

    alreadyAdded -> Status(
        Res.string.linked_vault_status_already_added,
        Signal.Ready,
        Res.string.linked_vault_status_already_added_hint,
    )

    !enabled -> Status(Res.string.linked_vault_setup_relay_storage, Signal.Attention)

    accountId == null -> incomingStatus()

    else -> outgoingStatus()
}

private fun VaultDestination.outgoingStatus() = when {
    sent != null && !ownGrant -> Status(Res.string.linked_vault_status_busy, Signal.Info)

    sent != null && confirmed -> Status(
        Res.string.linked_vault_status_sent,
        Signal.Sent,
        if (sent.header.storage) {
            Res.string.linked_vault_status_sent_hint
        } else {
            Res.string.linked_vault_status_sent_no_storage_hint
        },
    )

    sent != null -> Status(
        Res.string.linked_vault_status_sending,
        Signal.Waiting,
        Res.string.linked_vault_status_sending_hint,
    )

    source == null -> Status(Res.string.error_native_pair_account_unavailable, Signal.Attention)

    source.refusal != null -> Status(source.refusal.text, Signal.Attention)

    !ready -> invitationOfflineStatus

    else -> resultStatus()
}

private fun VaultDestination.incomingStatus() = when {
    starts != null -> Status(Res.string.linked_vault_status_clock_skew, Signal.Attention)
    held -> Status(Res.string.linked_vault_status_already_here, Signal.Info)
    pending != null && !ready -> invitationOfflineStatus
    missed && pending == null -> Status(Res.string.linked_vault_status_missed, Signal.Expired)
    else -> null
}

private fun VaultDestination.resultStatus(): Status {
    val setup = when {
        key != null -> null
        platform == "macos" -> Res.string.linked_vault_setup_mac_hint
        else -> Res.string.linked_vault_setup_required_remote
    }
    return when (result) {
        InvitationRecord.Result.Unavailable ->
            Status(Res.string.error_linked_vault_delivery_failed, Signal.Attention, setup)

        InvitationRecord.Result.Rejected -> Status(Res.string.error_linked_vault_rejected, Signal.Attention, setup)

        InvitationRecord.Result.Declined -> Status(Res.string.linked_vault_status_declined, Signal.Info, setup)

        InvitationRecord.Result.Expired -> Status(Res.string.linked_vault_status_expired, Signal.Expired, setup)

        InvitationRecord.Result.Withdrawn -> Status(Res.string.linked_vault_status_withdrawn, Signal.Info, setup)

        InvitationRecord.Result.Accepted, null -> if (setup == null) {
            Status(Res.string.linked_vault_status_ready, Signal.Ready)
        } else {
            Status(Res.string.linked_vault_setup_remote, Signal.Attention, setup)
        }
    }
}

// Only a visible invitation collects this timer. No storage reads are needed to refresh its label.
internal fun TranslatorScope.countdown(
    dates: DateFormatter,
    time: Long,
    clock: Clock = Clock.System,
) = flow {
    val deadline = Instant.fromEpochMilliseconds(time)
    val exact = dates.formatDateTime(deadline)
    while (true) {
        val remaining = deadline - clock.now()
        emit(LinkedVaultState.Expiry(invitationExpiry(remaining, exact), expired = remaining <= Duration.ZERO))
        if (remaining <= Duration.ZERO) break
        delay(minOf(remaining, 1.minutes))
    }
}.distinctUntilChanged()

internal suspend fun TranslatorScope.invitationExpiry(
    remaining: Duration,
    deadline: String,
): String = when {
    remaining <= Duration.ZERO -> translate(Res.string.linked_vault_status_expired)

    remaining < 1.minutes -> translate(Res.string.linked_vault_expiry_soon, deadline)

    else -> {
        val (unit, value) = when {
            remaining.inWholeDays > 0 -> Res.plurals.days_plural to remaining.inWholeDays
            remaining.inWholeHours > 0 -> Res.plurals.hours_plural to remaining.inWholeHours
            else -> Res.plurals.minutes_plural to remaining.inWholeMinutes
        }
        val relative = translate(unit, value.toInt(), value.toString())
        translate(Res.string.linked_vault_expiry, relative, deadline)
    }
}

private suspend fun TranslatorScope.fingerprintText(fingerprint: String) =
    translate(Res.string.generic_detail_pair, translate(Res.string.app_link_device_fingerprint), fingerprint)

private suspend fun TranslatorScope.relayText(relay: String?) =
    translate(Res.string.linked_vault_relay_label, relay ?: KeyguardRelayDefaults.RELAY_URL)
