package com.artemchep.keyguard.feature.yubikey

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.common.exception.YubiKeyAuthCanceledException
import com.artemchep.keyguard.common.model.PureYubiKeyAuthPrompt
import com.artemchep.keyguard.common.model.YubiKeyAuthPrompt
import com.artemchep.keyguard.feature.keyguard.unlock.KeyPromptFocus
import com.artemchep.keyguard.feature.keyguard.unlock.WatchFocus
import com.artemchep.keyguard.feature.keyguard.unlock.rememberKeyPromptFocus
import com.artemchep.keyguard.feature.keyguard.unlock.whenForeground
import com.artemchep.keyguard.platform.requireSecurityKeyAccess
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.unlock_yubikey_title
import com.artemchep.keyguard.res.yubikey_error_title
import com.artemchep.keyguard.res.yubikey_inspect_note
import com.artemchep.keyguard.res.yubikey_inspect_title
import com.artemchep.keyguard.res.yubikey_touch_note
import com.artemchep.keyguard.res.yubikey_usb_title
import com.artemchep.keyguard.res.yubikey_usb_touch_the_gold_sensor_note
import com.artemchep.keyguard.ui.CollectedEffect
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.util.yubikey.NativeYubiKeyClient
import com.artemchep.keyguard.util.yubikey.YubiKeyException
import com.artemchep.keyguard.util.yubikey.YubiKeyFailure
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation
import com.artemchep.keyguard.util.yubikey.YubiKeyResult
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import org.jetbrains.compose.resources.stringResource

private const val DEVICE_POLL_INTERVAL_MS = 250L
private val DEVICE_WAIT_TIMEOUT = 30.seconds

@Composable
actual fun YubiKeyPromptEffect(flow: Flow<PureYubiKeyAuthPrompt>) {
    val focus = rememberKeyPromptFocus()
    val events = focus.whenForeground(flow)
    val requests = remember(events) {
        events.mapNotNull { event ->
            (event as? YubiKeyAuthPrompt)?.let { prompt ->
                if (!focus.canStart(prompt.automatic)) return@mapNotNull null
                val operation = YubiKeyOperation.ChallengeResponse(prompt.slot, prompt.challenge, prompt.automatic)
                NativePrompt(operation) { result ->
                    prompt.onComplete(result.map { (it as YubiKeyResult.Response).bytes })
                }
            }
        }
    }
    NativePromptEffect(requests, focus)
}

@Composable
internal actual fun YubiKeyProvisionProbeEffect(flow: Flow<YubiKeyProvisionProbePrompt>) {
    val requests = remember(flow) {
        flow.map { prompt ->
            NativePrompt(YubiKeyOperation.Inspect(prompt.slot)) { result ->
                prompt.onComplete(result.map {
                    YubiKeyProvisionProbeResult(prompt.slot, (it as YubiKeyResult.SlotStatus).configured)
                })
            }
        }
    }
    NativePromptEffect(requests)
}

@Composable
internal actual fun YubiKeyProvisionEffect(flow: Flow<YubiKeyProvisionPrompt>) {
    val requests = remember(flow) {
        flow.map { prompt ->
            val operation = YubiKeyOperation.Provision(prompt.slot, prompt.challenge, prompt.secret, prompt.overwrite)
            NativePrompt(operation) { result ->
                prompt.secret.fill(0)
                prompt.onComplete(result.map { (it as YubiKeyResult.Response).bytes })
            }
        }
    }
    NativePromptEffect(requests)
}

private class NativePrompt(
    val operation: YubiKeyOperation,
    val onComplete: (Either<Throwable, YubiKeyResult>) -> Unit,
) {
    val automatic: Boolean
        get() = (operation as? YubiKeyOperation.ChallengeResponse)?.requireTouchWait == true

    private var completed = false
    fun complete(result: Either<Throwable, YubiKeyResult>) {
        if (!completed) {
            completed = true
            onComplete(result)
        } else {
            result.getOrNull()?.let { (it as? YubiKeyResult.Response)?.bytes?.fill(0) }
        }
    }
}

@Suppress("TooGenericExceptionCaught") // Always finish the UI prompt on a native bridge failure.
@Composable
private fun NativePromptEffect(flow: Flow<NativePrompt>, focus: KeyPromptFocus? = null) {
    var pending by remember(flow) { mutableStateOf<NativePrompt?>(null) }
    CollectedEffect(flow) { prompt ->
        pending?.complete(YubiKeyAuthCanceledException().left())
        pending = prompt
    }
    val prompt = pending ?: return
    DisposableEffect(prompt) {
        onDispose { prompt.complete(YubiKeyAuthCanceledException().left()) }
    }
    focus?.WatchFocus(prompt, prompt.automatic) {
        if (pending === prompt) pending = null
    }
    LaunchedEffect(prompt) {
        val result = try {
            // An automatic prompt starts with the key connected: no polling for a late insertion.
            val timeout = if (prompt.automatic) Duration.ZERO else DEVICE_WAIT_TIMEOUT
            awaitYubiKey(prompt.operation, timeout).right()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            error.asYubiKeyAppException(prompt.operation.kind).left()
        }
        if (pending === prompt && focus?.canContinue(prompt.automatic) != false) {
            prompt.complete(result)
        } else {
            result.getOrNull()?.let { (it as? YubiKeyResult.Response)?.bytes?.fill(0) }
        }
        if (pending === prompt) pending = null
    }
    NativePromptDialog(prompt) { pending = null }
}

@Composable
private fun NativePromptDialog(prompt: NativePrompt, onCancel: () -> Unit) {
    val inspecting = prompt.operation is YubiKeyOperation.Inspect
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                when {
                    inspecting -> stringResource(Res.string.yubikey_inspect_title, prompt.operation.slot)
                    prompt.automatic -> stringResource(Res.string.unlock_yubikey_title)
                    else -> stringResource(Res.string.yubikey_usb_title)
                },
            )
        },
        text = {
            val note = when {
                inspecting -> Res.string.yubikey_inspect_note
                prompt.automatic -> Res.string.yubikey_usb_touch_the_gold_sensor_note
                else -> Res.string.yubikey_touch_note
            }
            Text(stringResource(note))
        },
        confirmButton = {
            TextButton(
                modifier = Modifier.focusOnDialogOpen(),
                onClick = onCancel,
            ) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}

private suspend fun awaitYubiKey(
    operation: YubiKeyOperation,
    timeout: Duration,
): YubiKeyResult {
    requireSecurityKeyAccess(Res.string.yubikey_error_title)
    val client = NativeYubiKeyClient()
    val start = TimeSource.Monotonic.markNow()
    while (true) {
        try {
            return client.execute(operation)
        } catch (error: YubiKeyException) {
            if (error.failure != YubiKeyFailure.NO_DEVICE || start.elapsedNow() >= timeout) throw error
            delay(DEVICE_POLL_INTERVAL_MS)
        }
    }
}
