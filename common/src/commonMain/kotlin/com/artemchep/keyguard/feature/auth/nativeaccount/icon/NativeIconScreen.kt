package com.artemchep.keyguard.feature.auth.nativeaccount.icon

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.entryicon.rememberEntryImageBitmap
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_change_icon_title
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.close
import com.artemchep.keyguard.res.entry_icon_choose_image
import com.artemchep.keyguard.res.native_icon_personal
import com.artemchep.keyguard.res.native_icon_personal_hint
import com.artemchep.keyguard.res.native_icon_shared
import com.artemchep.keyguard.res.native_icon_shared_hint
import com.artemchep.keyguard.res.native_icon_shared_missing
import com.artemchep.keyguard.res.native_icon_using_default
import com.artemchep.keyguard.res.native_icon_using_personal
import com.artemchep.keyguard.res.native_icon_using_shared
import com.artemchep.keyguard.res.remove
import com.artemchep.keyguard.res.save
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeIconScreen(state: NativeIconState) {
    val source = when {
        state.icons.personal != null -> Res.string.native_icon_using_personal
        state.icons.shared != null -> Res.string.native_icon_using_shared
        else -> Res.string.native_icon_using_default
    }
    Dialog(
        title = { Text(stringResource(Res.string.account_action_change_icon_title)) },
        content = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = Dimens.horizontalPadding),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(source), style = MaterialTheme.typography.labelLarge)
                IconChoice(state, IconAudience.Personal)
                if (state.owner || state.icons.shared != null || state.icons.sharedMissing) {
                    IconChoice(state, IconAudience.Shared)
                }
            }
        },
        actions = {
            TextButton(onClick = state.cancel, enabled = !state.busy) {
                Text(stringResource(if (state.pending == null) Res.string.close else Res.string.cancel))
            }
            state.save?.let { save ->
                TextButton(onClick = save, enabled = !state.busy) {
                    Text(stringResource(Res.string.save))
                }
            }
        },
    )
}

@Composable
private fun IconChoice(
    state: NativeIconState,
    audience: IconAudience,
) {
    val personal = audience == IconAudience.Personal
    val png = if (personal) state.icons.personal else state.icons.shared
    val title = if (personal) Res.string.native_icon_personal else Res.string.native_icon_shared
    val hint = if (personal) Res.string.native_icon_personal_hint else Res.string.native_icon_shared_hint
    val editable = personal || state.owner
    val missing = !personal && state.icons.sharedMissing
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        val bounds = Modifier.size(48.dp).align(Alignment.Top)
        val bitmap = png?.let { rememberEntryImageBitmap(it) }
        if (bitmap == null) {
            Avatar(modifier = bounds) {
                Icon(Icons.Outlined.Image, contentDescription = null)
            }
        } else {
            // Show the entire image that will be shared, including the edges outside the avatar.
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(title),
                modifier = bounds,
                contentScale = ContentScale.Fit,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium)
            if (missing) {
                Text(stringResource(Res.string.native_icon_shared_missing), style = MaterialTheme.typography.bodySmall)
            }
            if (editable && (state.pending == null || state.pending == audience)) {
                FlowRow {
                    TextButton(onClick = { state.choose(audience) }, enabled = !state.busy) {
                        Text(stringResource(Res.string.entry_icon_choose_image))
                    }
                    if (png != null || missing) {
                        TextButton(onClick = { state.remove(audience) }, enabled = !state.busy) {
                            Text(stringResource(Res.string.remove))
                        }
                    }
                }
            }
        }
    }
}
