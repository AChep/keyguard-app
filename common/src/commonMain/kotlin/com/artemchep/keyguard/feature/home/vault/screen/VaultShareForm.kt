package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.home.vault.component.CheckboxItem
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.feature.home.vault.component.RadioItem
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatTextFieldSurface
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.toolbar.CustomToolbar
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.content.CustomToolbarContent
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A step with a list. With content [belowTitle], the toolbar is the one of
 * the searchable lists; otherwise it is the large toolbar of the wizards.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareList(
    title: String,
    action: @Composable () -> Unit = {},
    belowTitle: (@Composable () -> Unit)? = null,
    navigationIcon: @Composable () -> Unit = { NavigationIcon() },
    listState: LazyListState = rememberLazyListState(),
    bottomBar: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val behavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = behavior,
        topBar = {
            if (belowTitle != null) {
                CustomToolbar(scrollBehavior = behavior) {
                    Column {
                        CustomToolbarContent(
                            title = title,
                            icon = navigationIcon,
                            actions = action,
                        )
                        belowTitle()
                    }
                }
            } else {
                LargeToolbar(
                    title = { Text(title) },
                    navigationIcon = navigationIcon,
                    actions = { action() },
                    scrollBehavior = behavior,
                )
            }
        },
        bottomBar = bottomBar,
        listState = listState,
        listContent = content,
    )
}

@Composable
internal fun ShareNoMatches() {
    EmptySearchView(
        text = { Text(stringResource(Res.string.quick_search_no_matches_title)) },
    )
}

/**
 * A row of a group. A row with a [checked] state is a radio button or a
 * check box; a row that only opens something shows a chevron; a row
 * without either is a static value, not a disabled one.
 */
@Composable
internal fun ShareRow(
    title: String,
    detail: String,
    shape: Int = LocalItemShapeState.current,
    leading: (@Composable RowScope.() -> Unit)? = null,
    checked: Boolean? = null,
    radio: Boolean = false,
    partial: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val titleContent = @Composable { Text(title) }
    val textContent = if (detail.isNotEmpty()) {
        @Composable { Text(detail) }
    } else {
        null
    }
    when {
        checked == null -> FlatItemSimpleExpressive(
            shapeState = shape,
            enabled = true,
            leading = leading,
            title = titleContent,
            text = textContent,
            trailing = if (onClick != null) {
                // composable
                { ChevronIcon() }
            } else {
                null
            },
            onClick = onClick,
        )

        radio -> RadioItem(
            shapeState = shape,
            leading = leading,
            title = titleContent,
            text = textContent,
            selected = checked,
            onClick = onClick,
        )

        else -> CheckboxItem(
            shapeState = shape,
            leading = leading,
            title = titleContent,
            text = textContent,
            boxAtEnd = true,
            checked = checked,
            indeterminate = partial,
            onCheckedChange = onClick?.let { action ->
                // lambda
                { action() }
            },
        )
    }
}

/**
 * The way out of a decision above its way on, as the access requests
 * stack them, in the bottom bar of a step.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ShareDecline(
    text: StringResource,
    onClick: () -> Unit,
) {
    OutlinedButton(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.fieldHorizontalPadding)
            .padding(bottom = 8.dp),
        shapes = ButtonDefaults.shapes(),
        onClick = onClick,
    ) {
        Text(stringResource(text))
    }
}

/** A short line above the action of a step, such as the count of what is selected. */
@Composable
internal fun ShareBarNote(text: String) {
    ShareNote(
        text = text,
        modifier = Modifier.padding(bottom = 8.dp),
        textAlign = TextAlign.Center,
    )
}

@Composable
internal fun rememberSharePassword(): TextFieldState {
    val password = remember { TextFieldState() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { password.clearText() }
    DisposableEffect(password) {
        onDispose { password.clearText() }
    }
    return password
}

/**
 * The app password, in the style of the password fields of the app. It
 * never shows its text and the keyboard action only hides the keyboard:
 * a request is approved with its button only.
 */
@Composable
internal fun SharePassword(password: TextFieldState) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    FlatTextFieldSurface(
        modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding),
        isError = false,
        isFocused = focused,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBox(main = Icons.Outlined.Password)
            Spacer(Modifier.width(16.dp))
            val expanded = focused || password.text.isNotEmpty()
            val contentColor = LocalContentColor.current
            BasicSecureTextField(
                state = password,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp),
                textStyle = LocalTextStyle.current.copy(
                    color = contentColor,
                    fontFamily = monoFontFamily,
                ),
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                interactionSource = interactionSource,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                textObfuscationMode = TextObfuscationMode.Hidden,
                decorator = TextFieldDecorator { innerTextField ->
                    PasswordDecoration(focused, expanded, innerTextField)
                },
            )
        }
    }
}

@Composable
private fun PasswordDecoration(
    focused: Boolean,
    expanded: Boolean,
    innerTextField: @Composable () -> Unit,
) {
    val label = stringResource(Res.string.app_password)
    val muted = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha)
    Column(
        modifier = Modifier.heightIn(min = 50.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        if (expanded) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = if (focused) MaterialTheme.colorScheme.primary else muted,
            )
        }
        Box(contentAlignment = Alignment.CenterStart) {
            if (!expanded) Text(text = label, color = muted)
            innerTextField()
        }
    }
}
