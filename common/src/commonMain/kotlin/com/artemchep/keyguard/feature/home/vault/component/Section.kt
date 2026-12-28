package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.HorizontalDivider

/**
 * Separates two groups of rows. With a [text] it is the label of the group
 * below. Without a [text] it is a gap, or a line if [divider] is `true`. By
 * default it is a gap on an expressive screen, where the rows are cards. For a
 * line on any screen use [SectionDivider].
 */
@Composable
fun Section(
    modifier: Modifier = Modifier,
    text: String? = null,
    caps: Boolean = true,
    divider: Boolean = !LocalExpressive.current,
) {
    if (text != null) {
        Text(
            modifier = modifier
                .padding(
                    vertical = Dimens.contentPadding
                        .coerceAtLeast(16.dp),
                    horizontal = Dimens.textHorizontalPadding,
                ),
            text = if (caps) text.uppercase() else text,
            style = MaterialTheme.typography.labelLarge,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
        )
    } else if (divider) {
        SectionDivider(
            modifier = modifier,
        )
    } else {
        // The items around add 3 dp of their own outer padding,
        // see FlatItemLayoutExpressive. Together the gap matches
        // the horizontal gap between an item and the screen edge.
        Spacer(
            modifier = modifier
                .height(Dimens.contentPadding - 3.dp),
        )
    }
}

/**
 * A line between two parts of a screen that differ in kind, such as the account
 * of an item and its fields.
 */
@Composable
fun SectionDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier
            .padding(
                vertical = 8.dp,
            ),
    )
}

/** The heading of a part of a page that has its own [Section]s, or that is mostly text. */
@Composable
fun LargeSection(
    modifier: Modifier = Modifier,
    text: String,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .padding(
                vertical = 16.dp,
                horizontal = Dimens.textHorizontalPadding,
            ),
    ) {
        val textStyle = MaterialTheme.typography.labelLarge
            .copy(
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
            )
        ProvideTextStyle(textStyle) {
            Text(
                modifier = Modifier
                    .weight(1f),
                text = text,
            )
            if (trailing != null) {
                Spacer(
                    modifier = Modifier
                        .width(8.dp),
                )
                trailing()
            }
        }
    }
}
