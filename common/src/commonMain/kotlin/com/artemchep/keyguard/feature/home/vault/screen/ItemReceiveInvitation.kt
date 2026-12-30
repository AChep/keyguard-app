package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingCodeQr
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingCodeRemaining
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.scaffoldContentWindowInsets
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.wizard.WizardNote
import com.artemchep.keyguard.ui.wizard.wizardHeadingStyle
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun ReceiveInvitation(
    code: String,
    seconds: Int,
    cancel: () -> Unit,
) {
    val image = @Composable {
        PairingCodeQr(
            code,
            PairingCodeRemaining(seconds.seconds, (seconds.seconds / ShareInvite.SETUP_MS.milliseconds).toFloat()),
        )
    }
    val actions = @Composable { ShareActionBar(stringResource(Res.string.cancel), cancel, tonal = true) }
    BoxWithConstraints {
        val largeText = LocalDensity.current.fontScale > SHARE_LARGE_TEXT_SCALE
        if (maxHeight < 600.dp || (largeText && maxWidth > maxHeight)) {
            ShortInvitation(seconds, image, actions)
        } else {
            ShareStatusPage(
                title = Res.string.item_receive_title,
                step = ReceiveStage.SCAN,
                compactToolbar = largeText,
                bottomBar = actions,
            ) {
                InvitationGuide(seconds, image = image)
            }
        }
    }
}

/** Scrolling cannot reveal a code taller than the viewport. Keep it beside the scrollable instructions. */
@Composable
private fun ShortInvitation(
    seconds: Int,
    image: @Composable () -> Unit,
    actions: @Composable () -> Unit,
) {
    Scaffold(
        contentWindowInsets = scaffoldContentWindowInsets,
        containerColor = LocalSurfaceColor.current,
        bottomBar = actions,
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            val scroll = rememberScrollState()
            val instructions = Modifier.receiveScrollIndicator(scroll).verticalScroll(scroll)
            // A split view would squeeze both the QR modules and the text. Fit the entire
            // code in the initial viewport and let the instructions scroll underneath.
            if (maxWidth < 480.dp) {
                // Keep breathing room around the ring. Where the code still fits at
                // a useful size, show the countdown before the scrolling instructions.
                val reserved = if (maxHeight >= 224.dp) 68.dp else 16.dp
                val size = minOf(maxWidth, (maxHeight - reserved).coerceAtLeast(112.dp) + Dimens.horizontalPadding * 2)
                Column(
                    instructions.padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.width(size)) { image() }
                    ShareCountdown(seconds)
                    InvitationGuide(seconds = 0)
                }
                return@BoxWithConstraints
            }
            Row(Modifier.widthIn(max = screenMaxWidth), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Box(Modifier.aspectRatio(1f), contentAlignment = Alignment.Center) { image() }
                }
                InvitationGuide(
                    seconds,
                    modifier = Modifier.weight(1f).then(instructions).padding(vertical = 12.dp),
                )
            }
        }
    }
}

@Composable
private fun InvitationGuide(
    seconds: Int,
    modifier: Modifier = Modifier,
    image: (@Composable () -> Unit)? = null,
) {
    val largeText = LocalDensity.current.fontScale > SHARE_LARGE_TEXT_SCALE
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (largeText) 8.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(Res.string.item_receive_scan_title),
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding).semantics { heading() },
            textAlign = TextAlign.Center,
            style = wizardHeadingStyle(compact = image == null || largeText),
        )
        image?.invoke()
        ShareCountdown(seconds)
        WizardNote(
            text = stringResource(Res.string.item_receive_scan_text, stringResource(Res.string.scanqr_title)),
            textAlign = TextAlign.Center,
        )
    }
}
