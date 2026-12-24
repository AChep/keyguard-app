package com.artemchep.keyguard.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.ui.theme.infoContainer
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.warningContainer

/** A short text on a colored background: a state such as "verified", or the error of a text field. */
@Composable
fun FlatTextFieldBadge(
    modifier: Modifier = Modifier,
    type: TextFieldModel.Vl.Type,
    text: String,
) {
    val icon = null
    val color = when (type) {
        TextFieldModel.Vl.Type.SUCCESS -> MaterialTheme.colorScheme.okContainer
        TextFieldModel.Vl.Type.INFO -> MaterialTheme.colorScheme.infoContainer
        TextFieldModel.Vl.Type.WARNING -> MaterialTheme.colorScheme.warningContainer
        TextFieldModel.Vl.Type.ERROR -> MaterialTheme.colorScheme.errorContainer
    }
    FlatTextFieldBadge(
        modifier = modifier
            .padding(
                top = 8.dp,
                bottom = 8.dp,
            ),
        backgroundColor = color,
        text = text,
        icon = icon,
    )
}

@Composable
fun FlatTextFieldBadge(
    modifier: Modifier = Modifier,
    backgroundColor: Color,
    text: String,
    icon: ImageVector? = null,
) {
    val backgroundColorState = animateColorAsState(
        targetValue = backgroundColor,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    val contentColor = run {
        val color = if (backgroundColor.luminance() > 0.5f) {
            Color.Black
        } else {
            Color.White
        }
        val tint = backgroundColor.copy(alpha = 0.1f)
        tint.compositeOver(color)
    }
    val contentColorState = animateColorAsState(
        targetValue = contentColor,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .drawBehind {
                val color = backgroundColorState.value
                drawRect(color)
            }
            .padding(
                top = 4.dp,
                bottom = 4.dp,
                start = 8.dp,
                end = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExpandedIfNotEmptyForRow(
            valueOrNull = icon,
        ) {
            Icon(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(14.dp),
                imageVector = it,
                contentDescription = null,
                tint = contentColorState.value,
            )
        }
        Text(
            modifier = Modifier
                .animateContentSize(),
            text = text,
            color = contentColorState.value,
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** The [FlatTextFieldBadge] of the [error], or of the [badge] if there is no error. */
@Composable
fun FlatTextFieldBadgeLegacy(
    modifier: Modifier = Modifier,
    badge: TextFieldModel.Vl? = null,
    error: String? = null,
) {
    val type = when {
        error != null -> TextFieldModel.Vl.Type.ERROR
        badge != null -> badge.type
        else -> TextFieldModel.Vl.Type.ERROR
    }
    FlatTextFieldBadge(
        modifier = modifier,
        type = type,
        text = error ?: badge?.text ?: "",
    )
}
