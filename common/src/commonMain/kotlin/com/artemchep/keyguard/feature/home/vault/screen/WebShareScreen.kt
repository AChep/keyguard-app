package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.common.service.browser.VaultShareSession
import com.artemchep.keyguard.common.service.browser.WebShare
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.KeepScreenOnEffect
import com.artemchep.keyguard.ui.wizard.WizardDiscardDialog
import com.artemchep.keyguard.ui.wizard.WizardLayout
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
    val title = Res.string.item_share_title
    when (view.stage) {
        WebStage.SCAN -> WebShareIntro(view, scanned) { scan(view) }

        WebStage.CODE, WebStage.CONFIRM -> {
            val confirm = view.stage == WebStage.CONFIRM
            ShareVerification(
                title,
                stringResource(
                    if (confirm) Res.string.item_share_confirm_title else Res.string.item_share_code_title,
                    webReceiverAddress(),
                ),
                view.title,
                confirm = if (confirm) ({ view.submit() }) else null,
                cancel = cancel,
            )
        }

        WebStage.PICK, WebStage.SELECT, WebStage.REVIEW, WebStage.UNLOCK -> WebWizard(view, seconds, cancel)

        WebStage.LOADING, WebStage.PREPARING, WebStage.SENDING -> WizardLayout {
            WebProgress(view, background, cancel)
        }

        WebStage.RECEIVED, WebStage.CANCELED, WebStage.FAILED, WebStage.UNCERTAIN -> WizardLayout {
            WebResult(view)
        }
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
        title = Res.string.item_share_title,
        step = view.stage,
        bottomBar = {
            if (transferring && background) {
                ShareActionBar(
                    text = stringResource(Res.string.web_share_background_button),
                    onClick = { controller.queue(NavigationIntent.Pop) },
                    secondary = ShareAction(Res.string.cancel, cancel),
                )
            } else {
                ShareActionBar(stringResource(Res.string.cancel), cancel, tonal = true)
            }
        },
    ) { stage ->
        val keepOpen = if (background) null else stringResource(Res.string.web_share_keep_open_note)
        when (stage) {
            WebStage.SENDING -> ShareTransfer(view.progress, sending = true, note = keepOpen)
            WebStage.PREPARING -> ShareStatus(Res.string.web_share_preparing_title, detail = keepOpen)
            else -> ShareStatus(Res.string.loading)
        }
    }
}
