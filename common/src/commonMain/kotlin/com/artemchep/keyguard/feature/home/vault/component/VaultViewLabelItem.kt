package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha

@Composable
fun VaultViewLabelItem(
    modifier: Modifier = Modifier,
    item: VaultViewItem.Label,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.textHorizontalPadding,
                vertical = 8.dp,
            ),
        horizontalArrangement = item.horizontalArrangement,
    ) {
        val textAlign = if (item.horizontalArrangement == Arrangement.Center) {
            TextAlign.Center
        } else {
            TextAlign.Start
        }
        Text(
            text = item.labelText(MaterialTheme.colorScheme.primary),
            textAlign = textAlign,
            style = MaterialTheme.typography.labelMedium,
            color =
            if (item.error) {
                MaterialTheme.colorScheme.error
            } else {
                LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha)
            },
        )
    }
}

/** Only the styled spans trigger the label's action. */
@Composable
fun VaultViewItem.Label.labelText(linkColor: Color): AnnotatedString {
    val open = onClick ?: return text
    return remember(this, linkColor) {
        val link = LinkAnnotation.Clickable(
            tag = id,
            styles = TextLinkStyles(style = SpanStyle(color = linkColor)),
            linkInteractionListener = { open() },
        )
        buildAnnotatedString {
            append(text)
            text.spanStyles.forEach { span ->
                addLink(link, span.start, span.end)
            }
        }
    }
}
