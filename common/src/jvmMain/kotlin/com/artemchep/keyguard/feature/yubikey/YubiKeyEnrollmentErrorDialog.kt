package com.artemchep.keyguard.feature.yubikey

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.artemchep.keyguard.URL_DOCS_YUBIKEY_LINUX
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
internal fun YubiKeyEnrollmentErrorDialog(
    error: YubiKeyEnrollmentError,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = koinInject<ClipboardService>()
    val navigation = LocalNavigationController.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(textResource(error.title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = stringResource(Res.string.yubikey_slot_label, error.slot),
                    style = MaterialTheme.typography.labelLarge,
                )
                SelectionContainer { Text(textResource(error.text)) }
                if (CurrentPlatform is Platform.Desktop.Linux) {
                    TextButton(onClick = {
                        navigation.queue(NavigationIntent.NavigateToBrowser(URL_DOCS_YUBIKEY_LINUX))
                    }) {
                        Text(stringResource(Res.string.learn_more))
                    }
                }
                TextButton(onClick = { clipboard.setPrimaryClip(error.details, concealed = false) }) {
                    Text(stringResource(Res.string.yubikey_copy_details))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.close)) }
        },
        confirmButton = {
            TextButton(onClick = onRetry) { Text(stringResource(Res.string.retry)) }
        },
    )
}
