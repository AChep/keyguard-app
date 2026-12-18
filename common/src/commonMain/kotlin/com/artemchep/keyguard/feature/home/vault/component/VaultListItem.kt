package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PhoneIphone
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import arrow.core.partially1
import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.fileName
import com.artemchep.keyguard.common.model.fileSize
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.entryicon.EntryImageView
import com.artemchep.keyguard.feature.entryicon.rememberEntryImageBitmap
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.model.VaultItem2
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.feature.home.vault.search.query.compiler.VaultTextField
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.AvatarBadgeIcon
import com.artemchep.keyguard.ui.AvatarBuilder
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.DropdownScope
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.animatedConcealedText
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.IconSmallBox
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.KeyguardFavourite
import com.artemchep.keyguard.ui.icons.KeyguardGpgKey
import com.artemchep.keyguard.ui.icons.KeyguardNote
import com.artemchep.keyguard.ui.icons.KeyguardPasskey
import com.artemchep.keyguard.ui.icons.KeyguardSshKey
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.rightClickable
import com.artemchep.keyguard.ui.surface.LocalSurfaceElevation
import com.artemchep.keyguard.ui.surface.surfaceNextGroupColorToElevationColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.toColor
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.isDark
import com.artemchep.keyguard.ui.theme.selectedContainer
import com.artemchep.keyguard.ui.util.DividerColor
import com.artemchep.keyguard.ui.util.HorizontalDivider
import org.jetbrains.compose.resources.stringResource
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.painterResource
import kotlin.math.ln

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
        expressive = true,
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
fun Section(
    modifier: Modifier = Modifier,
    text: String? = null,
    caps: Boolean = true,
    expressive: Boolean = false,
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
    } else if (expressive) {
        // The items around add 3 dp of their own outer padding,
        // see FlatItemLayoutExpressive. Together the gap matches
        // the horizontal gap between an item and the screen edge.
        Spacer(
            modifier = Modifier
                .height(Dimens.contentPadding - 3.dp),
        )
    } else {
        HorizontalDivider(
            modifier = modifier
                .padding(
                    vertical = 8.dp,
                ),
        )
    }
}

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

@Composable
fun ColumnScope.VaultItemTextContent(
    item: VaultItemPresentation,
    textMaxLines: Int = if (item.source.type == DSecret.Type.SecureNote) 4 else 2,
) {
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
    shapeState: Int = ShapeState.ALL,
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

@Composable
inline fun <T : Any> SmartBadgeList(
    modifier: Modifier = Modifier,
    items: List<T>,
    crossinline key: (T) -> Any,
    crossinline item: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) {
        return
    }

    SmartBadgeListContainer(
        modifier = modifier,
    ) {
        items.forEach {
            key(key(it)) {
                item(it)
            }
        }
    }
}

@Composable
fun SmartBadgeListContainer(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

@Composable
fun SmartBadge(
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null,
    title: String?,
    text: String?,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val updatedOnClick by rememberUpdatedState(onClick)

    val shape = MaterialTheme.shapes.small
    val backgroundModifier = if (selected) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(4.dp)
        Modifier
            .background(tintColor)
    } else if (updatedOnClick != null) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(1.dp)
        Modifier
            .background(tintColor)
    } else {
        Modifier
    }
    val borderModifier = if (!selected && updatedOnClick == null) {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(1.dp)
        Modifier
            .border(Dp.Hairline, tintColor, shape)
    } else {
        Modifier
    }
    Row(
        modifier = modifier
            .then(borderModifier)
            .clip(shape)
            .then(backgroundModifier)
            .clickable(enabled = updatedOnClick != null) {
                updatedOnClick?.invoke()
            }
            .padding(
                start = 8.dp,
                end = 8.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(16.dp),
            ) {
                icon()
            }
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
        }
        Text(
            modifier = Modifier
                .widthIn(max = 128.dp)
                .alignByBaseline(),
            text = title
                ?: stringResource(Res.string.empty_value),
            color = if (title != null) {
                LocalContentColor.current
            } else {
                LocalContentColor.current
                    .combineAlpha(DisabledEmphasisAlpha)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (text != null) {
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
            Text(
                modifier = Modifier
                    .widthIn(max = 128.dp)
                    .alignByBaseline(),
                text = text,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private enum class Try {
    CHECKBOX,
    CHEVRON,
    NONE,
}

val expressiveInnerCornerSize = CornerSize(4.dp)

@Composable
fun FlatDropdownSimpleExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = ShapeState.ALL,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    shape: Shape? = null,
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: List<ContextItem> = emptyList(),
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown.isNotEmpty() || onClick != null || onLongClick != null,
    rowModifier: Modifier = Modifier,
) {
    FlatDropdownLayoutExpressive(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = shapeState,
        expressive = expressive,
        padding = padding,
        shape = shape,
        contentPadding = contentPadding,
        leadingSpacing = leadingSpacing,
        content = content,
        dropdown = if (dropdown.isNotEmpty()) {
            // composable
            {
                // A menu opened from the keyboard focuses the selected
                // option. A pointer opens it in touch mode.
                val inputModeManager = LocalInputModeManager.current
                val openedInKeyboard = remember {
                    inputModeManager.inputMode == InputMode.Keyboard
                }
                val focused = if (openedInKeyboard) {
                    dropdown.firstOrNull { action ->
                        action is FlatItemAction && action.selected && action.onClick != null
                    }
                } else {
                    null
                }
                dropdown.forEach { action ->
                    DropdownMenuItemFlat(
                        action = action,
                        modifier = if (action === focused) {
                            Modifier.focusOnDialogOpen()
                        } else {
                            Modifier
                        },
                    )
                }
            }
        } else {
            null
        },
        footer = footer,
        leading = leading,
        trailing = trailing,
        onClick = onClick,
        onLongClick = onLongClick,
        enabled = enabled,
        rowModifier = rowModifier,
    )
}

@Composable
fun FlatDropdownLayoutExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = ShapeState.ALL,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    shape: Shape? = null,
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    dropdown: (@Composable DropdownScope.() -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = dropdown != null || onClick != null || onLongClick != null,
    rowModifier: Modifier = Modifier,
) {
    var isContentDropdownExpanded by remember { mutableStateOf(false) }
    FlatItemLayoutExpressive(
        modifier = modifier,
        elevation = elevation,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = shapeState,
        expressive = expressive,
        padding = padding,
        shape = shape,
        contentPadding = contentPadding,
        leadingSpacing = leadingSpacing,
        content = {
            content()

            // Inject the dropdown popup to the bottom of the
            // content.
            val onDismissRequest = {
                isContentDropdownExpanded = false
            }
            KeyguardDropdownMenu(
                expanded = isContentDropdownExpanded,
                onDismissRequest = onDismissRequest,
            ) {
                dropdown?.invoke(this)
            }
        },
        footer = footer,
        leading = leading,
        trailing = trailing,
        onClick = when {
            onClick != null -> onClick
            dropdown != null -> {
                // lambda
                {
                    isContentDropdownExpanded = !isContentDropdownExpanded
                }
            }

            else -> null
        },
        onLongClick = onLongClick,
        enabled = enabled,
        rowModifier = rowModifier,
    )
}

@Composable
fun FlatItemSimpleExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = ShapeState.ALL,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
    rowModifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) = FlatItemLayoutExpressive(
    modifier = modifier,
    elevation = elevation,
    backgroundColor = backgroundColor,
    contentColor = contentColor,
    shapeState = shapeState,
    expressive = expressive,
    padding = padding,
    content = {
        FlatItemTextContent(
            title = title,
            text = text,
        )
    },
    footer = footer,
    leading = leading,
    trailing = trailing,
    onClick = onClick,
    onLongClick = onLongClick,
    enabled = enabled,
    rowModifier = rowModifier,
    interactionSource = interactionSource,
)

@Composable
fun FlatItemLayoutExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    contentColor: Color = backgroundColor
        .takeIf { it.isSpecified }
        ?.let { contentColorFor(it) }
        ?: LocalContentColor.current,
    shapeState: Int = ShapeState.ALL,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    // Overrides the shape that the shape state picks.
    shape: Shape? = null,
    // Padding around the leading, content and trailing slots.
    contentPadding: PaddingValues? = null,
    leadingSpacing: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = onClick != null,
    rowModifier: Modifier = Modifier,
    interactionSource: MutableInteractionSource? = null,
) {
    val haptic by rememberUpdatedState(LocalHapticFeedback.current)
    val background = run {
        val color = rememberFlatSurfaceExpressiveColor(
            elevation = elevation,
            backgroundColor = backgroundColor,
            expressive = expressive,
        )
        Modifier
            .drawBehind {
                drawRect(color)
            }
    }
    val surfaceShape: Shape = shape ?: surfaceShape(
        shapeState = shapeState,
        expressive = expressive,
    )
    val dimens = Dimens
    val outerHorizontalPadding: Dp = dimens.contentPadding
    val innerHorizontalPadding: Dp = dimens.contentPadding
    val innerVerticalPadding: Dp
    if (expressive) {
        innerVerticalPadding = 10.dp
    } else {
        innerVerticalPadding = 8.dp
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (padding != null) {
                    Modifier
                        .padding(padding)
                } else {
                    // Should match the values defined at
                    // defaultFlatItemPaddingValues()
                    Modifier
                        .padding(
                            start = outerHorizontalPadding,
                            end = outerHorizontalPadding,
                            top = 1.dp,
                            bottom = 2.dp, // in Android notifications the margin is 3 dp
                        )
                },
            )
            .clip(surfaceShape)
            .then(background),
    ) {
        Row(
            modifier = rowModifier
                .fillMaxWidth()
                .flatItemClickable(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    enabled = enabled,
                    interactionSource = interactionSource,
                )
                .minimumInteractiveComponentSize()
                .padding(
                    contentPadding ?: PaddingValues(
                        horizontal = innerHorizontalPadding,
                        vertical = innerVerticalPadding,
                    ),
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompositionLocalProvider(
                LocalContentColor provides contentColor
                    .let { color ->
                        if (enabled) {
                            color
                        } else {
                            color.combineAlpha(alpha = DisabledEmphasisAlpha)
                        }
                    },
            ) {
                if (leading != null) {
                    CompositionLocalProvider(
                        LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                    ) {
                        leading()
                    }
                    Spacer(Modifier.width(leadingSpacing))
                }
                Column(
                    modifier = Modifier
                        .weight(1f),
                ) {
                    content()
                }
                if (trailing != null) {
                    Spacer(Modifier.width(16.dp))
                    trailing()
                }
            }
        }
        if (footer != null) {
            footer()
        }
    }
}

/**
 * Clicks of a flat item. An item with nothing to click is not clickable,
 * and is reported as disabled only if not [enabled].
 */
@Composable
private fun Modifier.flatItemClickable(
    onClick: (() -> Unit)?,
    onLongClick: (() -> Unit)?,
    enabled: Boolean,
    interactionSource: MutableInteractionSource?,
): Modifier {
    val onClickState = rememberUpdatedState(onClick)
    if (onClick == null && onLongClick == null) {
        return this
            .semantics(mergeDescendants = true) {
                if (!enabled) disabled()
            }
    }
    return this
        .combinedClickable(
            interactionSource = interactionSource,
            indication = LocalIndication.current,
            enabled = onClick != null,
            onLongClick = onLongClick,
        ) {
            onClickState.value?.invoke()
        }
        .rightClickable(onLongClick)
}

@Composable
fun defaultFlatItemPaddingValues() = PaddingValues(
    start = Dimens.contentPadding,
    end = Dimens.contentPadding,
    top = 1.dp,
    bottom = 2.dp, // in Android notifications the margin is 3 dp
)

@Composable
fun rememberFlatSurfaceExpressiveColor(
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    expressive: Boolean = LocalExpressive.current,
): Color {
    val color = if (backgroundColor.isSpecified || !expressive) {
        val bg = backgroundColor.takeIf { it.isSpecified }
            ?: Color.Transparent
        val fg = MaterialTheme.colorScheme.surfaceColorAtElevationSemi(elevation)
        fg.compositeOver(bg)
    } else {
        if (elevation.value > 0f) {
            surfaceNextGroupColorToElevationColor(0f)
        } else {
            val surfaceElevation = LocalSurfaceElevation.current
            surfaceNextGroupColorToElevationColor(surfaceElevation.to)
        }
    }
    return color
}

@Composable
fun FlatSurfaceExpressive(
    modifier: Modifier = Modifier,
    elevation: Dp = 0.dp,
    backgroundColor: Color = Color.Unspecified,
    shapeState: Int = ShapeState.ALL,
    expressive: Boolean = LocalExpressive.current,
    padding: PaddingValues? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val background = run {
        val color = rememberFlatSurfaceExpressiveColor(
            elevation = elevation,
            backgroundColor = backgroundColor,
            expressive = expressive,
        )
        Modifier
            .drawBehind {
                drawRect(color)
            }
    }

    val shape: Shape = surfaceShape(
        shapeState = shapeState,
        expressive = expressive,
    )
    val horizontalPadding: Dp = Dimens.contentPadding
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (padding != null) {
                    Modifier
                        .padding(padding)
                } else Modifier
                    .padding(
                        start = horizontalPadding,
                        end = horizontalPadding,
                        top = 1.dp,
                        bottom = 2.dp, // in Android notifications the margin is 3 dp
                    ),
            )
            .clip(shape)
            .then(background),
    ) {
        content()
    }
}

@Composable
fun rememberSecretAccentColor(
    accentLight: Color,
    accentDark: Color,
): Color {
    val color = LocalContentColor.current
    val accent = if (color.luminance() > 0.5f) accentDark else accentLight
    return accent.combineAlpha(alpha = color.alpha)
}

@Composable
fun rememberSecretAccentColor(
    accentLight: ArgbColor,
    accentDark: ArgbColor,
): Color = rememberSecretAccentColor(
    accentLight = accentLight.toColor(),
    accentDark = accentDark.toColor(),
)

@Composable
fun surfaceShape(shapeState: Int, expressive: Boolean): CornerBasedShape {
    val shape: CornerBasedShape
    if (expressive) {
        val shapeSrc = MaterialTheme.shapes.large
        shape = when (shapeState) {
            ShapeState.START -> shapeSrc
                .copy(
                    bottomStart = expressiveInnerCornerSize,
                    bottomEnd = expressiveInnerCornerSize,
                )

            ShapeState.CENTER -> shapeSrc
                .copy(
                    topStart = expressiveInnerCornerSize,
                    topEnd = expressiveInnerCornerSize,
                    bottomStart = expressiveInnerCornerSize,
                    bottomEnd = expressiveInnerCornerSize,
                )

            ShapeState.END -> shapeSrc
                .copy(
                    topStart = expressiveInnerCornerSize,
                    topEnd = expressiveInnerCornerSize,
                )

            ShapeState.ALL -> shapeSrc
            else -> shapeSrc
        }
    } else {
        shape = MaterialTheme.shapes.large
    }
    return shape
}

@Composable
fun surfaceColorAtElevation(color: Color, elevation: Dp): Color {
    return if (color == MaterialTheme.colorScheme.surface) {
        MaterialTheme.colorScheme.surfaceColorAtElevation(elevation)
    } else {
        color
    }
}

@Composable
fun ColorScheme.localSurfaceColorAtElevation(
    surface: Color,
    elevation: Dp,
): Color {
    val tint = surfaceColorAtElevationSemi(elevation = elevation)
    return if (tint.isSpecified) {
        tint.compositeOver(surface)
    } else {
        surface
    }
}

/**
 * Returns the [ColorScheme.surface] color with an alpha of the [ColorScheme.surfaceTint] color
 * overlaid on top of it.
 * Computes the surface tonal color at different elevation levels e.g. surface1 through surface5.
 *
 * @param elevation Elevation value used to compute alpha of the color overlay layer.
 */
fun ColorScheme.surfaceColorAtElevation(
    elevation: Dp,
): Color {
    val tint = surfaceColorAtElevationSemi(elevation = elevation)
    return if (tint.isSpecified) {
        tint.compositeOver(surface)
    } else {
        surface
    }
}

/**
 * Returns the [ColorScheme.surface] color with an alpha of the [ColorScheme.surfaceTint] color
 * overlaid on top of it.
 * Computes the surface tonal color at different elevation levels e.g. surface1 through surface5.
 *
 * @param elevation Elevation value used to compute alpha of the color overlay layer.
 */
fun ColorScheme.surfaceColorAtElevationSemi(
    elevation: Dp,
): Color {
    if (elevation == 0.dp) return Color.Unspecified
    val alpha = ((4.5f * ln(elevation.value + 1)) + 2f) / 100f
    return surfaceTint.combineAlpha(alpha = alpha)
}

private fun Modifier.vaultImage() = fillMaxSize()
    .padding(3.dp)
    .clip(CircleShape)

@Composable
fun BoxScope.VaultItemIcon2(
    icon: VaultItemIcon,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
) {
    when (icon) {
        is VaultItemIcon.CustomImage -> {
            val bitmap = rememberEntryImageBitmap(icon.png)
            if (bitmap != null) {
                EntryImageView(
                    bitmap = bitmap,
                    modifier = modifier.vaultImage(),
                )
            } else {
                VaultItemIcon2(
                    icon = icon.fallback,
                    modifier = modifier,
                    color = color,
                )
            }
        }

        is VaultItemIcon.VectorIcon -> {
            Icon(
                modifier = modifier
                    .align(Alignment.Center),
                imageVector = icon.imageVector,
                contentDescription = null,
                tint = color,
            )
        }

        is VaultItemIcon.TextIcon -> {
            val circleColor = Color.White
                .combineAlpha(0.1f)
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(circleColor),
            ) {
                Text(
                    modifier = Modifier
                        .align(Alignment.Center),
                    text = icon.text,
                    textAlign = TextAlign.Center,
                    color = color,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        is VaultItemIcon.ImageIcon -> {
            Image(
                modifier = modifier.vaultImage(),
                painter = painterResource(icon.imageRes),
                contentDescription = null,
            )
        }

        is VaultItemIcon.WebsiteIcon,
        is VaultItemIcon.AppIcon,
            -> {
            val fallback = when (icon) {
                is VaultItemIcon.WebsiteIcon -> icon.fallback
                is VaultItemIcon.AppIcon -> icon.fallback
            }
            var failed by remember(icon) {
                mutableStateOf(false)
            }
            if (failed && fallback != null) {
                VaultItemIcon2(
                    icon = fallback,
                    modifier = modifier,
                    color = color,
                )
            } else {
                FaviconIcon(
                    modifier = modifier.vaultImage(),
                    imageModel = {
                        when (icon) {
                            is VaultItemIcon.WebsiteIcon -> icon.data
                            is VaultItemIcon.AppIcon -> icon.data
                        }
                    },
                    onError = if (fallback != null) {
                        {
                            failed = true
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
fun AccountListItemTextIcon(
    modifier: Modifier = Modifier,
    item: VaultItemPresentation,
) = AccountListItemTextIcon(
    modifier = modifier,
    icon = item.icon,
    accentLight = item.accentLight,
    accentDark = item.accentDark,
    active = item.source.service.remote != null,
    favorite = item.favourite,
    reprompt = item.source.reprompt,
    attachments = item.attachments,
)

/**
 * The avatar of an item, with the badges of the vault list.
 *
 * @param active The item belongs to a synced account.
 */
@Composable
fun AccountListItemTextIcon(
    icon: VaultItemIcon,
    accentLight: Color,
    accentDark: Color,
    active: Boolean,
    favorite: Boolean,
    reprompt: Boolean,
    attachments: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = rememberSecretAccentColor(
        accentLight = accentLight,
        accentDark = accentDark,
    )
    AvatarBuilder(
        modifier = modifier,
        icon = icon,
        accent = accent,
        active = active,
        badge = {
            if (favorite) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.KeyguardFavourite,
                )
            }
            if (reprompt) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.Lock,
                )
            }
            if (attachments) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.KeyguardAttachment,
                )
            }
        },
    )
}
