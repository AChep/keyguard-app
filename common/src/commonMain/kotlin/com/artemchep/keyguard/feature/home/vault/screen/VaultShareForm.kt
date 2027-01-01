package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.home.vault.component.CheckboxItem
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.feature.home.vault.component.RadioItem
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.FlatTextFieldSurface
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.scaffoldContentWindowInsets
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.toolbar.CustomToolbar
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.SmallToolbar
import com.artemchep.keyguard.ui.toolbar.content.CustomToolbarContent
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.tooltip.Tooltip
import com.artemchep.keyguard.ui.wizard.LocalCompactWizard
import com.artemchep.keyguard.ui.wizard.WizardCompactHeading
import com.artemchep.keyguard.ui.wizard.WizardNote
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * A step with a list. With content [belowTitle], the toolbar is the one of
 * the searchable lists. The [compactToolbar] of a short window leaves more
 * room for the list.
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
    compactToolbar: Boolean = LocalCompactWizard.current,
    adaptiveActions: Boolean = false,
    content: LazyListScope.() -> Unit,
) {
    val behavior = ToolbarBehavior.behavior()
    // Center the rows while keeping the wheel and scrollbar active in the margins.
    BoxWithConstraints {
        val gutter = ((maxWidth - screenMaxWidth) / 2).coerceAtLeast(0.dp)
        // Measure the complete action area, including wrapped translations and stacked buttons.
        // Leave the toolbar and at least one field visible. Keep both warning and approval in
        // the same slot when they need to scroll, until the window or text size changes.
        val density = LocalDensity.current
        val minBody = with(density) { (64.dp + 56.dp * fontScale).roundToPx() }
        val maxBarHeight = constraints.maxHeight - minBody
        var scrollActions by remember(constraints, density) { mutableStateOf(false) }
        ScaffoldLazyColumn(
            modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
            expressive = true,
            contentWindowInsets = scaffoldContentWindowInsets.union(WindowInsets(left = gutter, right = gutter)),
            topAppBarScrollBehavior = behavior,
            topBar = {
                ShareListToolbar(title, action, navigationIcon, belowTitle, compactToolbar, gutter, behavior)
            },
            bottomBar = {
                if (!scrollActions) {
                    if (adaptiveActions && compactToolbar) {
                        Box(
                            Modifier.onSizeChanged { size ->
                                if (size.height > maxBarHeight) scrollActions = true
                            },
                        ) { bottomBar() }
                    } else {
                        bottomBar()
                    }
                }
            },
            listState = listState,
            listContent = {
                content()
                if (scrollActions) item("share.actions") { bottomBar() }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareListToolbar(
    title: String,
    action: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit,
    belowTitle: (@Composable () -> Unit)?,
    compactToolbar: Boolean,
    gutter: Dp,
    behavior: TopAppBarScrollBehavior,
) {
    if (compactToolbar) {
        SmallToolbar(
            title = { WizardCompactHeading(title, maxLines = 2) },
            navigationIcon = navigationIcon,
            actions = { action() },
            scrollBehavior = behavior,
        )
    } else if (belowTitle != null) {
        CustomToolbar(scrollBehavior = behavior) {
            Column {
                CustomToolbarContent(
                    title = title,
                    icon = navigationIcon,
                    actions = action,
                )
                Box(Modifier.padding(horizontal = gutter)) { belowTitle() }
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
}

@Composable
internal fun ShareToolbarAction(
    label: StringResource,
    icon: ImageVector,
    onClick: () -> Unit,
    tint: Color = MaterialTheme.colorScheme.primary,
) {
    val text = stringResource(label)
    if (LocalCompactWizard.current || LocalDensity.current.fontScale > SHARE_LARGE_TEXT_SCALE) {
        Tooltip(valueOrNull = text, tooltip = { Text(it) }) {
            IconButton(onClick = onClick) { Icon(icon, contentDescription = text, tint = tint) }
        }
    } else {
        TextButton(onClick = onClick) { Text(text, color = tint) }
    }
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
    field: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val titleContent = @Composable {
        if (field) {
            ShareFieldValue(title, detail)
        } else {
            Text(title, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content))
        }
    }
    val textContent = if (!field && detail.isNotEmpty()) {
        @Composable { Text(detail, style = LocalTextStyle.current.copy(textDirection = TextDirection.Content)) }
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

@Composable
private fun ShareFieldValue(
    title: String,
    detail: String,
) {
    Column {
        FlatItemTextContent2(
            title = { Text(title) },
            text = {
                Text(
                    detail.ifEmpty { stringResource(Res.string.empty_value) },
                    style = LocalTextStyle.current.copy(
                        fontFamily = monoFontFamily,
                        textDirection = TextDirection.Content,
                    ),
                )
            },
        )
    }
}

/** A short line above the action of a step, such as the count of what is selected. */
@Composable
internal fun ShareBarNote(text: String) {
    WizardNote(
        text = text,
        modifier = Modifier.padding(bottom = 8.dp),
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
