package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.common.service.browser.PhoneShare
import com.artemchep.keyguard.common.service.browser.PhoneShareState
import com.artemchep.keyguard.common.service.browser.PhoneStage
import com.artemchep.keyguard.common.service.browser.VaultShareSession
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.ShapedIcon
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun PhoneShareScreen(
    share: PhoneShare,
    session: VaultShareSession,
    scanned: Boolean = false,
    scan: () -> Unit,
) {
    val state by share.state.collectAsState()
    val background by session.background.collectAsState()
    ShareUnlockEffect(state.unlock)
    if (state.stage != PhoneStage.SCAN) {
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session.detach() }
    }
    PhoneShareContent(state, background, scan, share::end, scanned)
}

@Composable
internal fun PhoneShareContent(
    state: PhoneShareState,
    background: Boolean,
    scan: () -> Unit,
    end: () -> Unit,
    scanned: Boolean = false,
) {
    val title = Res.string.phone_share_title
    when (state.stage) {
        PhoneStage.SCAN -> PhoneShareIntro(scanned, scan)

        PhoneStage.CODE, PhoneStage.CONFIRM -> ShareVerification(
            title,
            stringResource(
                if (state.confirm == null) Res.string.phone_share_code_title else Res.string.phone_share_confirm_title,
            ),
            checkNotNull(state.digits),
            state.seconds,
            state.confirm,
            end,
        )

        PhoneStage.REVIEW -> {
            val review = checkNotNull(state.review)
            key(review) {
                ShareLayout { compact -> PhoneReviewPage(review, state.seconds, compact, end) }
            }
        }

        PhoneStage.ENDED, PhoneStage.EMPTY, PhoneStage.FAILED,
        PhoneStage.CONNECTING, PhoneStage.READY, PhoneStage.CHECKING,
        -> PhoneStatus(state, background, end)
    }
}

@Composable
private fun PhoneShareIntro(
    scanned: Boolean,
    scan: () -> Unit,
) {
    val first = if (scanned) {
        stringResource(Res.string.phone_share_check_step_title) to
            stringResource(Res.string.scanqr_confirm_browser_text)
    } else {
        stringResource(Res.string.phone_share_scan_step_title) to
            stringResource(
                Res.string.phone_share_scan_text,
                stringResource(Res.string.browser_extension_phone_use_button),
                stringResource(Res.string.browser_extension_phone_show_qr_button),
            )
    }
    val steps = listOf(
        first,
        stringResource(Res.string.vault_share_verify_step_title) to stringResource(
            if (scanned) Res.string.phone_share_scanned_verify_step_text else Res.string.phone_share_verify_step_text,
        ),
        stringResource(Res.string.phone_share_fill) to stringResource(Res.string.phone_share_fill_step_text),
    )
    ShareIntro(
        title = Res.string.phone_share_title,
        warning = Res.string.phone_share_scan_warning,
        scanned = scanned,
        scan = scan,
        steps = steps,
        infoText = Res.string.phone_share_encryption_text,
    ) {
        ShareHeader(
            title = stringResource(Res.string.phone_share_scan_title),
            text = stringResource(Res.string.phone_share_intro_text),
        )
    }
}

@Composable
private fun PhoneStatus(
    state: PhoneShareState,
    background: Boolean,
    end: () -> Unit,
) {
    val controller = LocalNavigationController.current
    val active = state.stage == PhoneStage.CONNECTING ||
        state.stage == PhoneStage.READY || state.stage == PhoneStage.CHECKING
    ShareStatusPage(
        title = Res.string.phone_share_title,
        step = state.stage.takeUnless { it == PhoneStage.CHECKING },
        bottomBar = {
            if (active) {
                ShareActionBar(stringResource(Res.string.phone_share_end_access_button), end, tonal = true)
            } else {
                ShareActionBar(stringResource(Res.string.done), { controller.queue(NavigationIntent.Pop) })
            }
        },
    ) { stage ->
        when (stage) {
            PhoneStage.READY -> PhoneReady(state.seconds, background)

            PhoneStage.CONNECTING -> ShareStatus(
                Res.string.passkey_hybrid_connecting,
                stringResource(Res.string.passkey_hybrid_connecting_text),
            )

            PhoneStage.ENDED -> ShareOutcomeStatus(Res.string.phone_share_ended_title, ShareOutcome.NEUTRAL)

            PhoneStage.EMPTY -> ShareOutcomeStatus(
                Res.string.autofill_no_matching_logins,
                ShareOutcome.NEUTRAL,
                stringResource(Res.string.phone_share_empty_text),
            )

            PhoneStage.FAILED -> ShareOutcomeStatus(
                Res.string.phone_share_failed_title,
                ShareOutcome.FAILED,
                stringResource(Res.string.phone_share_failed_text),
            )

            else -> error("Expected a browser access status")
        }
    }
}

@Composable
private fun PhoneReady(
    seconds: Int,
    background: Boolean,
) {
    ShareStatus(
        title = Res.string.phone_share_ready_title,
        detail = stringResource(
            if (background) Res.string.phone_share_ready_background_text else Res.string.phone_share_ready_text,
        ),
        icon = {
            ShapedIcon(
                icon = Icons.Outlined.Devices,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        },
    ) { ShareCountdown(seconds) }
}
