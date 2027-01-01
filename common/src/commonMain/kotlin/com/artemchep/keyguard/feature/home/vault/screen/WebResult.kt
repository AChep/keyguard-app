package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.artemchep.keyguard.common.service.browser.WebReceipt
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.auth.keyguard.pairing.formatPairingCountdown
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.isNavigationNodeFinishing
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.wizard.WizardNote
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.seconds

/** A receipt belongs to the visible route, independently of the already completed transfer. */
@Composable
internal fun WebResult(view: WebView) {
    val entry = LocalNavigationEntry.current
    val controller = LocalNavigationController.current
    val top = LocalNavigationRouter.current.value.lastOrNull() === entry
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var closing by remember(view) { mutableStateOf(false) }
    val active = top && !closing && !isNavigationNodeFinishing()
    val done = {
        if (active && !closing && !entry.isDestroyed) {
            closing = true
            controller.queue(NavigationIntent.PopById(entry.id, exclusive = false))
        }
    }
    val receipt = view.receipt
    var seconds by remember(view) { mutableIntStateOf(WebReceipt.CLOSE_AFTER_SECONDS) }
    if (receipt != null && active && lifecycle == Lifecycle.State.RESUMED) {
        LaunchedEffect(view) {
            countDownWebReceipt({ seconds = it }, done)
        }
    }
    ShareStatusPage(
        title = Res.string.item_share_title,
        step = view.stage,
        bottomBar = {
            ShareActionBar(stringResource(Res.string.done), done) {
                if (receipt != null) {
                    ShareBarNote(
                        stringResource(Res.string.web_share_closing_in, formatPairingCountdown(seconds.seconds)),
                    )
                }
            }
        },
    ) { stage ->
        WebResultContent(stage, receipt)
    }
}

@Composable
private fun WebResultContent(
    stage: WebStage,
    receipt: WebReceipt?,
) {
    when (stage) {
        WebStage.RECEIVED -> ShareOutcomeStatus(Res.string.item_share_delivered_title, ShareOutcome.RECEIVED) {
            val sent = checkNotNull(receipt)
            Text(
                webSelectionSummary(sent.fields, sent.files),
                style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                textAlign = TextAlign.Center,
            )
            WizardNote(stringResource(Res.string.web_share_data_sent, sent.size), textAlign = TextAlign.Center)
        }

        WebStage.CANCELED -> ShareOutcomeStatus(Res.string.web_share_canceled_title, ShareOutcome.CANCELED)

        WebStage.FAILED -> ShareOutcomeStatus(
            Res.string.web_share_failed_title,
            ShareOutcome.FAILED,
            stringResource(Res.string.web_share_failed_text),
        )

        WebStage.UNCERTAIN -> ShareOutcomeStatus(
            Res.string.web_share_uncertain_title,
            ShareOutcome.UNCERTAIN,
            stringResource(Res.string.item_share_uncertain_text),
        )

        else -> error("Expected a transfer result")
    }
}

internal suspend fun countDownWebReceipt(
    onTick: (Int) -> Unit,
    onDone: () -> Unit,
) {
    for (remaining in WebReceipt.CLOSE_AFTER_SECONDS downTo 1) {
        onTick(remaining)
        delay(1.seconds)
    }
    onDone()
}
