package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.common.service.browser.VaultShareSession
import com.artemchep.keyguard.common.service.browser.WebShare
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.copy.formatPercentage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStagePhase
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.KeepScreenOnEffect
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.wizard.WizardDiscardDialog
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun WebShareScreen(
    share: WebShare,
    session: VaultShareSession,
    scanned: Boolean = false,
    scan: (WebView) -> Unit,
) {
    val view by share.state.collectAsState()
    val background by session.background.collectAsState()
    ShareUnlockEffect(view.unlock)
    if (view.stage != WebStage.SCAN) {
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { session.detach() }
    }
    val seconds = share.seconds.collectAsState()
    WebShareNavigation(view, share::cancel) { cancel ->
        WebShareContent(view, background, scan, cancel, scanned) { seconds.value }
    }
}

@Composable
internal fun WebShareNavigation(
    view: WebView,
    onCancel: () -> Unit,
    content: @Composable (cancel: () -> Unit) -> Unit,
) {
    var leaving by remember(view) { mutableStateOf(false) }
    val cancel: () -> Unit = if (view.connected) ({ leaving = true }) else onCancel
    val entry = LocalNavigationEntry.current
    val back = view.back ?: cancel.takeIf { view.connected }
    if (back != null) {
        DisposableEffect(entry, view) {
            val remove = entry.interceptBackPress(back)
            onDispose { remove() }
        }
    }
    content(cancel)
    if (leaving) {
        WizardDiscardDialog(
            title = stringResource(Res.string.web_share_end_title),
            text = stringResource(Res.string.web_share_end_text),
            action = stringResource(Res.string.web_share_end_button),
            onDiscard = onCancel,
            onDismiss = { leaving = false },
        )
    }
}

@Composable
internal fun WebShareContent(
    view: WebView,
    background: Boolean,
    scan: (WebView) -> Unit,
    cancel: () -> Unit,
    scanned: Boolean = false,
    seconds: () -> Int = { 0 },
) {
    val title = Res.string.web_share_title
    when (view.stage) {
        WebStage.SCAN -> WebShareIntro(view, scanned) { scan(view) }

        WebStage.CODE, WebStage.CONFIRM -> {
            val confirm = view.stage == WebStage.CONFIRM
            ShareVerification(
                title,
                stringResource(
                    if (confirm) Res.string.web_share_confirm_title else Res.string.web_share_code_title,
                    webReceiverAddress(),
                ),
                view.title,
                confirm = if (confirm) ({ view.submit() }) else null,
                cancel = cancel,
            )
        }

        WebStage.PICK, WebStage.SELECT, WebStage.REVIEW, WebStage.UNLOCK -> WebWizard(view, seconds, cancel)

        WebStage.LOADING, WebStage.PREPARING, WebStage.SENDING -> WebProgress(view, background, cancel)

        WebStage.RECEIVED, WebStage.CANCELED, WebStage.FAILED, WebStage.UNCERTAIN -> WebResult(view)
    }
}

@Composable
private fun WebProgress(
    view: WebView,
    background: Boolean,
    cancel: () -> Unit,
) {
    val transferring = view.stage == WebStage.PREPARING || view.stage == WebStage.SENDING
    if (transferring) KeepScreenOnEffect()
    val controller = LocalNavigationController.current
    ShareStatusPage(
        title = Res.string.web_share_title,
        step = view.stage.takeIf { transferring },
        bottomBar = {
            if (transferring && background) {
                ShareActionBar(
                    text = stringResource(Res.string.web_share_background_button),
                    onClick = { controller.queue(NavigationIntent.Pop) },
                ) {
                    ShareDecline(Res.string.cancel, cancel)
                }
            } else {
                ShareActionBar(stringResource(Res.string.cancel), cancel, tonal = true)
            }
        },
    ) { stage ->
        val keepOpen = if (background) null else stringResource(Res.string.web_share_keep_open_note)
        if (stage == WebStage.SENDING) {
            WebSending(view.progress, keepOpen)
        } else {
            ShareStatus(Res.string.web_share_preparing_title, detail = keepOpen)
        }
    }
}

/**
 * The transfer, as the pairing shows its transfer: the percentage the
 * browser acknowledged, then a wait for its receipt. Only the receipt
 * tells that the item arrived.
 */
@Composable
private fun WebSending(
    progress: Int,
    keepOpen: String?,
) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        PairingStage(PairingStagePhase.TRANSFERRING)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.textHorizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val waiting = progress >= COMPLETE_PERCENT
        // Announced once when the wait starts; the percentage is not announced on each tick.
        Text(
            text = if (waiting) {
                stringResource(Res.string.web_share_waiting_for_receipt)
            } else {
                stringResource(Res.string.web_share_sending_title, formatPercentage(progress))
            },
            modifier = Modifier.semantics {
                heading()
                if (waiting) liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        LinearProgressIndicator(
            progress = { progress.toFloat() / COMPLETE_PERCENT },
            modifier = Modifier.fillMaxWidth(),
        )
        if (keepOpen != null) {
            Text(
                text = keepOpen,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
                textAlign = TextAlign.Center,
            )
        }
    }
}

private const val COMPLETE_PERCENT = 100
