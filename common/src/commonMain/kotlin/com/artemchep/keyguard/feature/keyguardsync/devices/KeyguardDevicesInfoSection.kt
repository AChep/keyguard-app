package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.InfoParagraph
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** The [notes], a title and a text each, under an info icon. */
@Composable
internal fun KeyguardDevicesInfoSection(
    notes: List<Pair<StringResource, StringResource>>,
) {
    InfoNote(modifier = Modifier.padding(top = 32.dp)) {
        notes.forEach { (title, text) ->
            InfoParagraph(stringResource(title), stringResource(text))
        }
    }
}
