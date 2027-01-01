package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment_preview_json_collapsed
import com.artemchep.keyguard.res.attachment_preview_json_expanded
import com.artemchep.keyguard.res.vault_share_full_field_name
import com.artemchep.keyguard.ui.icons.ExpandableIcon
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.stringResource

private const val EXPANDED_ROTATION = 180f

/** Separate from the checkbox so inspecting a name never changes which fields are sent. */
@Composable
internal fun ShareFullFieldName(
    index: Int,
    label: String,
) {
    ShareDisclosure(stringResource(Res.string.vault_share_full_field_name, index + 1)) {
        Box(Modifier.padding(horizontal = Dimens.textHorizontalPadding)) {
            ReceivedValue(label)
        }
    }
}

@Composable
internal fun ShareDisclosure(
    title: String,
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(
        if (expanded) Res.string.attachment_preview_json_expanded else Res.string.attachment_preview_json_collapsed,
    )
    TextButton(
        onClick = { expanded = !expanded },
        modifier = Modifier.padding(horizontal = Dimens.contentPadding).semantics { stateDescription = description },
        contentPadding = PaddingValues(0.dp),
    ) {
        Text(title)
        ExpandableIcon(Modifier.rotate(if (expanded) EXPANDED_ROTATION else 0f))
    }
    if (expanded) content()
}
