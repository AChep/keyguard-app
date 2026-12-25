package com.artemchep.keyguard.feature.confirmation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.common.VisibilityState
import com.artemchep.keyguard.feature.auth.common.VisibilityToggle
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.dialog.DialogFormKeyboard
import com.artemchep.keyguard.feature.dialog.dialogEditorTabTraversal
import com.artemchep.keyguard.feature.dialog.rememberDialogFormKeyboard
import com.artemchep.keyguard.feature.filepicker.FileDropTargetBox
import com.artemchep.keyguard.feature.filepicker.FilePickerEffect
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.search.filter.component.FilterChipItemComposable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AutofillButton
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.ExpandedIfNotEmptyForRow
import com.artemchep.keyguard.ui.FlatItemLayout
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.PasswordStrengthBadge
import com.artemchep.keyguard.ui.flatItemLayoutPaddingValues
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import org.jetbrains.compose.resources.stringResource

@Composable
fun ConfirmationScreen(
    args: ConfirmationRoute.Args,
    transmitter: RouteResultTransmitter<ConfirmationResult>,
) {
    val state = confirmationState(
        args = args,
        transmitter = transmitter,
    )

    FilePickerEffect(
        flow = state.sideEffects.filePickerIntentFlow,
    )

    ConfirmationDialog(
        args = args,
        state = state,
    )
}

@Composable
internal fun ConfirmationDialog(
    args: ConfirmationRoute.Args,
    state: ConfirmationState,
) {
    val showContent = args.message != null || state.formError != null || args.items.isNotEmpty()
    Dialog(
        contentScrollable = !args.lazyItems,
        icon = args.icon,
        title = if (args.title != null) {
            // composable
            {
                Text(
                    text = args.title,
                )
                if (args.subtitle != null) {
                    Text(
                        text = args.subtitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = LocalContentColor.current
                            .combineAlpha(MediumEmphasisAlpha),
                    )
                }
            }
        } else {
            null
        },
        content = if (showContent) {
            // composable
            {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(),
                ) {
                    val items = state.items.getOrNull().orEmpty()
                    if (args.message != null) {
                        Text(
                            modifier = Modifier
                                .padding(horizontal = Dimens.horizontalPadding),
                            text = args.message,
                        )
                        if (items.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(16.dp))
                        }
                    }

                    state.formError?.let { error ->
                        Text(
                            modifier = Modifier.padding(horizontal = Dimens.horizontalPadding).padding(bottom = 8.dp),
                            text = error,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    ConfirmationForm(items, state.onConfirm, args.lazyItems)

                    if (state.items is Loadable.Loading) {
                        SkeletonItem()
                    }
                }
            }
        } else {
            null
        },
        actions = {
            if (args.docUrl != null) {
                val updatedNavigationController by rememberUpdatedState(LocalNavigationController.current)
                val updatedDocUrl by rememberUpdatedState(args.docUrl)
                TextButton(
                    modifier = Modifier,
                    onClick = {
                        val intent = NavigationIntent.NavigateToBrowser(updatedDocUrl)
                        updatedNavigationController.queue(intent)
                    },
                ) {
                    Text(
                        text = stringResource(Res.string.uri_action_launch_docs_title),
                    )
                }
                Spacer(
                    modifier = Modifier
                        .weight(1f),
                )
            }

            val updatedOnDeny by rememberUpdatedState(state.onDeny)
            val updatedOnConfirm by rememberUpdatedState(state.onConfirm)
            val items = state.items.getOrNull()
            TextButton(
                // Open on Cancel when no text field takes the initial focus.
                modifier = Modifier.focusOnDialogOpen(
                    state.onDeny != null && items != null && items.initialEditorKey == null,
                ),
                enabled = state.onDeny != null,
                onClick = {
                    updatedOnDeny?.invoke()
                },
            ) {
                Text(stringResource(Res.string.cancel))
            }
            TextButton(
                enabled = state.onConfirm != null,
                onClick = {
                    updatedOnConfirm?.invoke()
                },
            ) {
                Text(args.confirmLabel ?: stringResource(Res.string.ok))
            }
        },
    )
}

@Composable
internal fun ConfirmationForm(
    items: List<ConfirmationState.Item>,
    onConfirm: (() -> Unit)?,
    lazyItems: Boolean = false,
) {
    val list = if (lazyItems) rememberLazyListState() else null
    val keyboard = rememberDialogFormKeyboard(
        keys = items.filter { it.enabled }.map { it.key },
        initialEditor = items.initialEditorKey,
        onDone = onConfirm,
        showItem = { key ->
            val index = items.indexOfFirst { it.key == key }
            if (index >= 0) list?.scrollToItem(index)
        },
    )
    if (list != null) {
        LazyColumn(state = list) {
            itemsIndexed(items, key = { _, item -> item.key }) { index, item ->
                FormItem(item, keyboard, items.getOrNull(index - 1), index == items.lastIndex)
            }
        }
    } else {
        Column {
            items.forEachIndexed { index, item ->
                key(item.key) { FormItem(item, keyboard, items.getOrNull(index - 1), index == items.lastIndex) }
            }
        }
    }
}

@Composable
private fun FormItem(
    item: ConfirmationState.Item,
    keyboard: DialogFormKeyboard,
    previous: ConfirmationState.Item?,
    last: Boolean,
) {
    val separateGroup = item is ConfirmationState.Item.EnumItem && item.menu == null && item.title != null && !last
    // Rows that open a menu read as one list.
    val joined = previous == null || (previous.isMenu && item.isMenu)
    val modifier = if (item.enabled) Modifier else Modifier.alpha(DisabledEmphasisAlpha)
    ConfirmationItemContent(
        renderers = commonConfirmationItemRenderers,
        keyboard = keyboard,
        modifier = modifier.padding(
            top = if (joined) 0.dp else 8.dp,
            bottom = if (separateGroup) 8.dp else 0.dp,
        ),
        item = item,
    )
}

private val ConfirmationState.Item.isMenu: Boolean
    get() = this is ConfirmationState.Item.EnumItem && menu != null

/**
 * Only a text field takes the initial focus: Enter or Space on a focused
 * checkbox would toggle it, so other dialogs open on Cancel.
 */
private val List<ConfirmationState.Item>.initialEditorKey: String?
    get() = firstOrNull { it.enabled && it is ConfirmationState.Item.StringItem }?.key

private val commonConfirmationItemRenderers = ConfirmationItemRenderers(
    booleanItem = { modifier, item ->
        ConfirmationBooleanItem(
            modifier = modifier,
            item = item,
        )
    },
    stringItem = { modifier, item, keyboard ->
        ConfirmationStringItem(
            keyboard = keyboard,
            modifier = modifier,
            item = item,
        )
    },
    enumItem = { modifier, item ->
        val menu = item.menu
        if (menu != null) {
            ConfirmationMenuItem(
                modifier = modifier,
                item = item,
                menu = menu,
            )
        } else {
            ConfirmationEnumItem(
                modifier = modifier,
                item = item,
            )
        }
    },
    fileItem = { modifier, item ->
        ConfirmationFileItemDropTarget(
            modifier = modifier,
            item = item,
        )
    },
)

@Composable
private fun ConfirmationBooleanItem(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.BooleanItem,
) {
    FlatItemLayout(
        modifier = modifier,
        leading = {
            Checkbox(
                checked = item.value,
                onCheckedChange = null,
                enabled = item.enabled,
            )
        },
        content = {
            Column {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (item.text != null) {
                    Text(
                        text = item.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalContentColor.current
                            .combineAlpha(MediumEmphasisAlpha),
                        maxLines = item.textMaxLines,
                    )
                }
            }
        },
        onClick = if (item.enabled) {
            {
                val newValue = !item.value
                item.onChange.invoke(newValue)
            }
        } else {
            null
        },
    )
}

@Composable
private fun ConfirmationStringItem(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.StringItem,
    keyboard: DialogFormKeyboard,
) {
    val supportingError = item.state.error?.takeIf { item.password && item.ephemeral }
    val visibilityState = remember(item.sensitive) {
        VisibilityState(
            isVisible = !item.sensitive,
        )
    }
    Column(
        modifier = modifier,
    ) {
        FlatTextField(
            modifier = Modifier
                .padding(horizontal = Dimens.horizontalPadding),
            fieldModifier = keyboard.target(item.key)
                .dialogEditorTabTraversal(singleLine = item.singleLine)
                .semantics { supportingError?.let { error(it) } },
            showErrorBadge = supportingError == null,
            label = item.title,
            value = item.state,
            textStyle = when {
                item.monospace ->
                    TextStyle(
                        fontFamily = monoFontFamily,
                    )

                else -> LocalTextStyle.current
            },
            visualTransformation = if (visibilityState.isVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            keyboardOptions = when {
                item.password ->
                    KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                    )

                else -> KeyboardOptions.Default
            }.copy(imeAction = keyboard.imeAction(item.key, item.singleLine)),
            keyboardActions = keyboard.actions(item.key),
            incognito = item.sensitive || item.password,
            singleLine = item.singleLine,
            maxLines = if (item.singleLine) 1 else 8,
            trailing = {
                ConfirmationStringActions(item, visibilityState)
            },
            content = {
                ExpandedIfNotEmpty(
                    valueOrNull = Unit
                        .takeIf {
                            item.value.isNotEmpty() &&
                                    item.password &&
                                    item.state.error == null
                        },
                ) {
                    PasswordStrengthBadge(
                        modifier = Modifier
                            .padding(
                                top = 8.dp,
                                bottom = 8.dp,
                            ),
                        password = item.value,
                    )
                }
            },
        )
        if (supportingError != null) {
            Text(
                modifier = Modifier
                    .padding(horizontal = Dimens.textHorizontalPadding)
                    .padding(top = 4.dp),
                text = supportingError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (item.description != null) {
            Text(
                modifier = Modifier
                    .padding(
                        horizontal = Dimens.horizontalPadding,
                        vertical = 8.dp,
                    ),
                text = item.description,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
    }
}

@Composable
private fun ConfirmationStringActions(
    item: ConfirmationState.Item.StringItem,
    visibilityState: VisibilityState,
) {
    ExpandedIfNotEmptyForRow(
        Unit.takeIf { item.sensitive && item.enabled },
    ) {
        VisibilityToggle(
            visibilityState = visibilityState,
        )
    }
    ExpandedIfNotEmptyForRow(
        item.generator,
    ) { generator ->
        val key = when (generator) {
            ConfirmationState.Item.StringItem.Generator.Username -> "username"
            ConfirmationState.Item.StringItem.Generator.Password -> "password"
        }
        AutofillButton(
            key = key,
            username = generator == ConfirmationState.Item.StringItem.Generator.Username,
            password = generator == ConfirmationState.Item.StringItem.Generator.Password,
            // A programmatic insert: the command path bumps the
            // text revision so the field's edit buffer adopts it.
            onValueChange = item.state.onSetText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfirmationEnumItem(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.EnumItem,
) {
    Column(
        modifier = modifier,
    ) {
        if (item.title != null) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item.leading?.invoke()
                Text(text = item.title, style = MaterialTheme.typography.bodyMedium)
            }
        }
        FlowRow(
            modifier = Modifier
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item.items.forEach { item ->
                key(item.key) {
                    ConfirmationEnumItemItem(
                        modifier = Modifier,
                        item = item,
                    )
                }
            }
        }
        if (item.description != null) {
            Text(
                modifier = Modifier.padding(horizontal = Dimens.fieldHorizontalPadding).padding(top = 8.dp),
                text = item.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ExpandedIfNotEmpty(
            valueOrNull = item.doc,
        ) { doc ->
            Column {
                Spacer(
                    modifier = Modifier
                        .height(32.dp),
                )
                Icon(
                    modifier = Modifier
                        .padding(horizontal = Dimens.horizontalPadding),
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
                )
                Spacer(
                    modifier = Modifier
                        .height(16.dp),
                )
                Text(
                    modifier = Modifier
                        .padding(horizontal = Dimens.horizontalPadding)
                        .animateContentSize(),
                    text = doc.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
                )
                Spacer(
                    modifier = Modifier
                        .height(16.dp),
                )
                val updatedOnLearnMore by rememberUpdatedState(doc.onLearnMore)
                TextButton(
                    modifier = Modifier
                        .padding(horizontal = 12.dp),
                    enabled = updatedOnLearnMore != null,
                    onClick = {
                        updatedOnLearnMore?.invoke()
                    },
                ) {
                    Text(
                        text = stringResource(Res.string.learn_more),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmationEnumItemItem(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.EnumItem.Item,
) {
    FilterChipItemComposable(
        modifier = modifier,
        checked = item.selected,
        leading =
            if (item.icon != null) {
                // composable
                {
                    Icon(
                        item.icon,
                        null,
                    )
                }
            } else {
                null
            },
        title = item.title,
        text = item.text,
        onClick = item.onClick,
    )
}

@Composable
private fun ConfirmationFileItemDropTarget(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.FileItem,
) {
    FileDropTargetBox(
        modifier = modifier,
        text = stringResource(Res.string.file_drop_here),
        onFileDrop = item.onFileDrop.takeIf { item.enabled },
        // Cover the item's background, not its outer padding.
        overlayPadding = flatItemLayoutPaddingValues,
        textPadding = PaddingValues(horizontal = 16.dp),
    ) {
        ConfirmationFileItem(
            item = item,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConfirmationFileItem(
    modifier: Modifier = Modifier,
    item: ConfirmationState.Item.FileItem,
) {
    FlatItemLayout(
        modifier = modifier,
        leading = {
            val colorTarget = if (item.valid) {
                LocalContentColor.current
            } else {
                MaterialTheme.colorScheme.error
            }
            val colorState = animateColorAsState(
                targetValue = colorTarget,
                animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
            )
            Icon(
                imageVector = Icons.Outlined.AttachFile,
                contentDescription = null,
                tint = colorState.value,
            )
        },
        content = {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
            )

            val file = item.value
            if (file != null) {
                val name = file.name ?: file.uri.substringAfterLast('/')
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        modifier = Modifier
                            .weight(1f, fill = false),
                        text = name,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val size = remember() {
                        file.size?.let(::humanReadableByteCountSI)
                    }
                    if (size != null) {
                        Text(
                            text = size,
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalContentColor.current
                                .combineAlpha(MediumEmphasisAlpha),
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(Res.string.select_file),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalContentColor.current
                        .combineAlpha(MediumEmphasisAlpha),
                )
            }
        },
        trailing = {
            ExpandedIfNotEmptyForRow(item.onClear) { onClear ->
                IconButton(
                    onClick = onClear,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Clear,
                        contentDescription = null,
                    )
                }
            }
        },
        onClick = item.onSelect.takeIf { item.enabled },
    )
}
