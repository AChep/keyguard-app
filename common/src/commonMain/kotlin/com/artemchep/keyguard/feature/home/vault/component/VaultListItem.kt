package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountBalance
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import arrow.core.partially1
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconSmallBox
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.KeyguardConflicts
import com.artemchep.keyguard.ui.icons.KeyguardGpgKey
import com.artemchep.keyguard.ui.icons.KeyguardNote
import com.artemchep.keyguard.ui.icons.KeyguardPasskey
import com.artemchep.keyguard.ui.icons.KeyguardSshKey
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.theme.toColor
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.isDark
import com.artemchep.keyguard.ui.theme.selectedContainer
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun VaultListItem(
    modifier: Modifier = Modifier,
    item: VaultItem2,
) = when (item) {
    is VaultItem2.QuickFilters -> {
    }

    is VaultItem2.NoSuggestions -> {
        EmptyView(
            largeArtwork = false,
            icon = {
                Icon(Icons.Outlined.SearchOff, null)
            },
            text = {
                Text(
                    text = stringResource(Res.string.vault_main_no_suggested_items),
                )
            },
        )
    }

    is VaultItem2.NoItems -> {
        EmptyView(
            icon = {
                Icon(Icons.Outlined.SearchOff, null)
            },
            text = {
                Text(
                    text = stringResource(Res.string.items_empty_label),
                )
            },
        )
    }

    is VaultItem2.Section -> VaultListItemSection(modifier, item)
    is VaultItem2.Button -> VaultListItemButton(modifier, item)
    is VaultItem2.Item -> VaultListItemText(modifier, item)
}

@Composable
fun VaultListItemSection(
    modifier: Modifier = Modifier,
    item: VaultItem2.Section,
) {
    val text = item.text?.let { textResource(it) }
    Section(
        modifier = modifier,
        text = text,
        caps = item.caps,
        divider = false,
    )
}

@Composable
fun VaultListItemButton(
    modifier: Modifier = Modifier,
    item: VaultItem2.Button,
) {
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        leading = {
            val leading = item.leading
            if (leading != null) {
                Avatar {
                    leading.invoke()
                }
            }
        },
        title = {
            Text(
                text = item.title,
            )
        },
        onClick = item.onClick,
    )
}

@Composable
fun ColumnScope.VaultItemTextContent(
    item: VaultItemPresentation,
    textMaxLines: Int = if (item.source.type == DSecret.Type.SecureNote) 4 else 2,
) {
    if (item.source.isKeptCopy && item !is VaultItem2.Item) {
        Text(
            text = stringResource(Res.string.native_kept_copy_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    FlatItemTextContent(
        title = {
            val title = item.title
                .takeUnless { it.isEmpty() }
            if (title != null) {
                Text(
                    text = title,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Text(
                    text = stringResource(Res.string.empty_value),
                    color = LocalContentColor.current
                        .combineAlpha(DisabledEmphasisAlpha),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                )
            }
        },
        text = item.text
            ?.takeIf { it.isNotEmpty() }
            ?.let {
                // composable
                {
                    Text(
                        text = it,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = textMaxLines,
                    )
                }
            },
    )
}

@Composable
fun CompactVaultItem(
    modifier: Modifier = Modifier,
    item: VaultItemPresentation,
    elevation: Dp = 0.dp,
    shapeState: Int = LocalItemShapeState.current,
    padding: PaddingValues? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
) {
    FlatItemLayoutExpressive(
        modifier = modifier,
        elevation = elevation,
        shapeState = shapeState,
        padding = padding,
        content = {
            VaultItemTextContent(
                item = item,
                textMaxLines = 1,
            )
        },
        leading = {
            AccountListItemTextIcon(
                item = item,
            )
        },
        trailing = trailing,
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
fun VaultListItemText(
    modifier: Modifier = Modifier,
    item: VaultItem2.Item,
    leading: (@Composable RowScope.(@Composable () -> Unit) -> Unit)? = null,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val dropdownExpandedState = remember { mutableStateOf(false) }
    val dropdownExpand = remember {
        // lambda
        dropdownExpandedState::value::set
            .partially1(true)
    }
    val dropdownActions = item.action
        .let { it as? VaultItem2.Item.Action.Dropdown }
        .let { it?.actions.orEmpty() }
    // If we suddenly switch the mode of the items or items disappear,
    // then collapse the existing popup window.
    if (dropdownActions.isEmpty()) {
        dropdownExpandedState.value = false
    }

    val localStateSource = item.localStateSource
    val (opened, selectableItemState) = when (localStateSource) {
        is VaultItem2.Item.LocalStateSource.PerItem -> {
            val localState by localStateSource.stateFlow.collectAsState()
            localState.openedState.isOpened to localState.selectableItemState
        }

        is VaultItem2.Item.LocalStateSource.Shared -> {
            val interactionId = item.interactionId
            val itemStateFlow = remember(localStateSource, interactionId) {
                localStateSource.stateFlow
                    .map { it.forItem(interactionId) }
                    .distinctUntilChanged()
            }
            val itemState by itemStateFlow.collectAsState(
                initial = localStateSource.stateFlow.value.forItem(interactionId),
            )
            val onToggleSelection = remember(localStateSource, interactionId) {
                {
                    localStateSource.onToggleSelection(interactionId)
                }
            }
            val selectableItemState = SelectableItemState(
                selecting = itemState.selecting,
                selected = itemState.selected,
                can = localStateSource.canSelect,
                onClick = onToggleSelection.takeIf { itemState.selecting },
                onLongClick = onToggleSelection.takeIf {
                    !itemState.selecting && localStateSource.canSelect
                },
            )
            itemState.opened to selectableItemState
        }
    }

    val onClick = selectableItemState.onClick
    // fallback to default
        ?: when (item.action) {
            VaultItem2.Item.Action.None -> null
            is VaultItem2.Item.Action.Dropdown -> dropdownExpand
            is VaultItem2.Item.Action.Go -> item.action.onClick
        }.takeIf { selectableItemState.can }
    val onLongClick = selectableItemState.onLongClick

    val backgroundColor = when {
        selectableItemState.selected -> MaterialTheme.colorScheme.primaryContainer
        opened ->
            MaterialTheme.colorScheme.selectedContainer
                .takeIf { LocalHasDetailPane.current }
                ?: Color.Unspecified

        else -> Color.Unspecified
    }
    FlatItemLayoutExpressive(
        modifier = modifier,
        backgroundColor = backgroundColor,
        shapeState = item.shapeState,
        content = {
            VaultItemTextContent(item = item)

            content?.invoke(this)

            if (item.hasConflicts) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val color = MaterialTheme.colorScheme.primary
                    Icon(
                        imageVector = Icons.Outlined.KeyguardConflicts,
                        modifier = Modifier.size(16.dp),
                        tint = color,
                        contentDescription = null,
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = stringResource(Res.string.native_conflicts_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = color,
                    )
                }
            }

            item.searchContextBadge?.let { badge ->
                VaultItemSearchContextBadge(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth(),
                    badge = badge,
                )
            }

            if (item.token != null) {
                VaultViewTotpBadge2(
                    modifier = Modifier
                        .padding(top = 8.dp),
                    copyText = item.copyText,
                    totpToken = item.token,
                )
            }

            SmartBadgeList(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth(),
                items = item.passwords,
                key = { it.source.password.orEmpty() },
            ) { pwItem ->
                val password = remember(pwItem.conceal, pwItem.source.password) {
                    val raw = pwItem.source.password
                        ?: return@remember null
                    if (pwItem.conceal) {
                        obscurePassword(raw)
                    } else raw
                }
                SmartBadge(
                    modifier = Modifier,
                    icon = {
                        IconSmallBox(
                            main = Icons.Outlined.Password,
                        )
                    },
                    title = password,
                    text = null,
                    onClick = pwItem.onClick,
                )
            }

            SmartBadgeList(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth(),
                items = item.passkeys,
                key = { it.source.credentialId },
            ) {
                SmartBadge(
                    modifier = Modifier,
                    icon = {
                        IconSmallBox(
                            main = Icons.Outlined.Key,
                        )
                    },
                    title = it.source.userDisplayName,
                    text = it.source.rpId,
                    onClick = it.onClick,
                )
            }

            SmartBadgeList(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth(),
                items = item.attachments2,
                key = { it.source.id },
            ) {
                SmartBadge(
                    modifier = Modifier,
                    icon = {
                        IconSmallBox(
                            main = Icons.Outlined.KeyguardAttachment,
                        )
                    },
                    title = it.source.fileName(),
                    text = it.source.fileSize()
                        ?.let(::humanReadableByteCountSI).orEmpty(),
                    // TODO: I'm not sure what we can do by clicking
                    //  on the attachment. Would be nice to support the
                    //  whole feature set of the attachment item at some
                    //  point, although that would be pretty complicated.
                    onClick = null,
                )
            }

            // Inject the dropdown popup to the bottom of the
            // content.
            val onDismissRequest = {
                dropdownExpandedState.value = false
            }
            KeyguardDropdownMenu(
                expanded = dropdownExpandedState.value,
                onDismissRequest = onDismissRequest,
            ) {
                dropdownActions.forEach { action ->
                    DropdownMenuItemFlat(
                        action = action,
                    )
                }
            }
        },
        leading = {
            if (leading != null) {
                leading {
                    AccountListItemTextIcon(
                        modifier = Modifier,
                        item = item,
                    )
                }
            } else {
                AccountListItemTextIcon(
                    modifier = Modifier,
                    item = item,
                )
            }
        },
        trailing = {
            when (item.feature) {
                is VaultItem2.Item.Feature.Organization -> {
                    val backgroundColor = if (MaterialTheme.colorScheme.isDark) {
                        item.feature.accentColors.dark
                    } else {
                        item.feature.accentColors.light
                    }.toColor()
                    val contentColor = if (backgroundColor.luminance() > 0.5f) {
                        Color.Black
                    } else {
                        Color.White
                    }.combineAlpha(0.8f).compositeOver(backgroundColor)
                    Text(
                        modifier = Modifier
                            .widthIn(max = 80.dp)
                            .background(
                                backgroundColor,
                                MaterialTheme.shapes.small,
                            )
                            .padding(
                                horizontal = 6.dp,
                                vertical = 2.dp,
                            ),
                        text = item.feature.name,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }

                is VaultItem2.Item.Feature.Totp,
                is VaultItem2.Item.Feature.None,
                    -> {
                }
            }

            if (item.source.hasError) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    tint = MaterialTheme.colorScheme.error,
                    contentDescription = null,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            val tqry = when {
                selectableItemState.selecting -> Try.CHECKBOX
                item.action is VaultItem2.Item.Action.Go -> Try.CHEVRON
                else -> Try.NONE
            }
            Crossfade(
                modifier = Modifier
                    .size(
                        width = 36.dp,
                        height = 36.dp,
                    ),
                targetState = tqry,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    when (it) {
                        Try.CHECKBOX -> {
                            Checkbox(
                                checked = selectableItemState.selected,
                                onCheckedChange = null,
                            )
                        }

                        Try.CHEVRON -> {
                            ChevronIcon()
                        }

                        Try.NONE -> {}
                    }
                }
            }
        },
        onClick = onClick,
        onLongClick = onLongClick,
    )
}

@Composable
fun VaultItemSearchContextBadge(
    modifier: Modifier = Modifier,
    badge: VaultItem2.Item.SearchContextBadge,
) {
    SmartBadgeListContainer(
        modifier = modifier,
    ) {
        SmartBadge(
            modifier = Modifier,
            icon = {
                IconSmallBox(
                    main = resolveSearchContextBadgeIcon(badge.field),
                )
            },
            title = badge.text,
            text = null,
        )
    }
}

internal fun resolveSearchContextBadgeIcon(field: VaultTextField?): ImageVector =
    when (field) {
        VaultTextField.Title -> Icons.Outlined.Title
        VaultTextField.Url -> Icons.Outlined.Link
        VaultTextField.Host -> Icons.Outlined.KeyguardWebsite
        VaultTextField.Username -> Icons.Outlined.AlternateEmail
        VaultTextField.Email -> Icons.Outlined.Email
        VaultTextField.PasskeyRpId -> Icons.Outlined.KeyguardPasskey
        VaultTextField.IdentityName -> Icons.Outlined.Person
        VaultTextField.Phone -> Icons.Outlined.Phone
        VaultTextField.CardholderName -> Icons.Outlined.CreditCard
        VaultTextField.CardBrand -> Icons.Outlined.CreditCard
        VaultTextField.PasskeyDisplayName -> Icons.Outlined.KeyguardPasskey
        VaultTextField.AttachmentName -> Icons.Outlined.KeyguardAttachment
        VaultTextField.FieldName -> Icons.Outlined.Info
        VaultTextField.Note -> Icons.Outlined.KeyguardNote
        VaultTextField.Field -> Icons.Outlined.Info
        VaultTextField.Ssh -> Icons.Outlined.KeyguardSshKey
        VaultTextField.Gpg -> Icons.Outlined.KeyguardGpgKey
        VaultTextField.Password -> Icons.Outlined.Password
        VaultTextField.CardNumber -> Icons.Outlined.CreditCard
        VaultTextField.BankAccount -> Icons.Outlined.AccountBalance
        VaultTextField.DriversLicense -> Icons.Outlined.DirectionsCar
        VaultTextField.Passport -> Icons.Outlined.Public
        else -> Icons.Outlined.Info
    }

private enum class Try {
    CHECKBOX,
    CHEVRON,
    NONE,
}
