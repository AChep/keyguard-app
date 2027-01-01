package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.SimpleNote
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeAccountLoadError(
    message: StringResource,
    retry: () -> Unit,
) {
    FlatSimpleNote(
        type = SimpleNote.Type.ERROR,
        content = {
            EndOrBelowLayout(
                keepWords = true,
                end = {
                    TextButton(
                        onClick = retry,
                        contentPadding = PaddingValues(vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    ) {
                        Text(stringResource(Res.string.retry))
                    }
                },
            ) {
                Text(stringResource(message))
            }
        },
    )
}

@Composable
internal fun NativeAccountShowMore(
    label: StringResource,
    onClick: () -> Unit,
) {
    Section()
    FlatItemSimpleExpressive(
        leading = { Icon(Icons.Outlined.ExpandMore, contentDescription = null) },
        title = { Text(stringResource(label)) },
        onClick = onClick,
    )
}

@Composable
internal fun NativeAccountEmpty(
    message: StringResource,
    largeArtwork: Boolean = true,
) {
    EmptyView(
        largeArtwork = largeArtwork,
        text = {
            Text(
                text = stringResource(message),
                textAlign = TextAlign.Center,
                style = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
            )
        },
    )
}

/** Keep mixed-language text readable and align wrapped lines with the surrounding rows. */
@Composable
internal fun TextStyle.withContentDirection(): TextStyle = copy(
    textDirection = TextDirection.Content,
    textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
)
