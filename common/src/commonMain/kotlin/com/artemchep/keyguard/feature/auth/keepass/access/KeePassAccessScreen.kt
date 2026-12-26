package com.artemchep.keyguard.feature.auth.keepass.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun KeePassAccessScreen(state: KeePassAccessState) {
    AlertDialog(
        onDismissRequest = { if (!state.busy) state.onDismiss() },
        title = { Text(stringResource(Res.string.keepass_database_access)) },
        text = {
            val scroll = rememberScrollState()
            LaunchedEffect(state.busy, state.error) {
                if (state.busy || state.error != null) scroll.scrollTo(0)
            }
            Column(
                modifier = Modifier.verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                state.error?.let {
                    Text(
                        text = it,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(stringResource(Res.string.keepass_access_select, state.name))
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = state.onFile,
                    enabled = !state.busy,
                ) {
                    Text(stringResource(Res.string.choose_file))
                }
                state.onFolder?.let { choose ->
                    Text(stringResource(Res.string.keepass_access_folder))
                    OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = choose, enabled = !state.busy) {
                        Text(stringResource(Res.string.choose_folder))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = state.onDismiss, enabled = !state.busy) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
