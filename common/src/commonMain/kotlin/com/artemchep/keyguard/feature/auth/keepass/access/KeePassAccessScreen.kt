package com.artemchep.keyguard.feature.auth.keepass.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun KeePassAccessScreen(state: KeePassAccessState) {
    AlertDialog(
        onDismissRequest = { if (!state.busy) state.onDismiss() },
        title = { Text(stringResource(Res.string.keepass_database_access)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(Res.string.keepass_access_select, state.name))
                state.onFolder?.let { choose ->
                    Text(stringResource(Res.string.keepass_access_folder))
                    TextButton(onClick = choose, enabled = !state.busy) {
                        Text(stringResource(Res.string.choose_folder))
                    }
                }
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (state.busy) LinearProgressIndicator()
            }
        },
        confirmButton = {
            TextButton(onClick = state.onFile, enabled = !state.busy) {
                Text(stringResource(Res.string.choose_file))
            }
        },
        dismissButton = {
            TextButton(onClick = state.onDismiss, enabled = !state.busy) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
