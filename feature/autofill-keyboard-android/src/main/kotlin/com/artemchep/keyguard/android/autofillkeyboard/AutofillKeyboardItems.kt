package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroup
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardItem
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.FillKey
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import com.artemchep.keyguard.feature.home.vault.component.AccountListItemTextIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.autofill_keyboard_key_code
import com.artemchep.keyguard.res.password
import com.artemchep.keyguard.res.username
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.shape.LerpCornerShape
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.onSelectedContainer
import com.artemchep.keyguard.ui.theme.selectedContainer
import com.artemchep.keyguard.ui.totp.TotpRemainderRing
import com.artemchep.keyguard.ui.totp.produceTotpCode
import com.artemchep.keyguard.ui.totp.timeProgressOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val ItemStripHeight = 64.dp

private val ItemCardMinWidth = 160.dp

private val ItemCardMaxWidth = 240.dp

private val ItemGap = 8.dp

private val FillKeysHeight = 56.dp

/** The matched items, then the fill keys of the selected one. */
@Composable
internal fun ItemsBody(
    state: AutofillKeyboardState.Items,
    visuals: Map<ItemRef, AutofillKeyboardItemVisuals>,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        ItemStrip(
            items = state.items,
            selected = state.selected,
            visuals = visuals,
            onSelect = { ref -> onKey(AutofillKeyboardKey.Select(ref)) },
        )
        FillKeys(
            keys = state.keys,
            suggested = state.suggested,
            totpToken = visuals[state.selected]?.totpToken,
            onFillKey = { key -> onKey(AutofillKeyboardKey.Fill(key)) },
        )
    }
}

@Composable
private fun ItemStrip(
    items: List<AutofillKeyboardItem>,
    selected: ItemRef,
    visuals: Map<ItemRef, AutofillKeyboardItemVisuals>,
    onSelect: (ItemRef) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .height(ItemStripHeight)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ItemGap),
    ) {
        itemsIndexed(
            items = items,
            // A lazy key must fit in a bundle.
            key = { _, item -> "${item.ref.accountId}/${item.ref.cipherId}" },
        ) { index, item ->
            val widthModifier = if (items.size == 1) {
                Modifier.fillParentMaxWidth()
            } else {
                Modifier.widthIn(
                    min = ItemCardMinWidth,
                    max = ItemCardMaxWidth,
                )
            }
            ItemCard(
                modifier = widthModifier
                    .fillMaxHeight()
                    .testTag("kb:item:$index"),
                item = item,
                visuals = visuals[item.ref],
                selected = item.ref == selected,
                onClick = {
                    onSelect(item.ref)
                },
            )
        }
    }
}

/** An item of the strip. The selected one morphs into a pill. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ItemCard(
    item: AutofillKeyboardItem,
    visuals: AutofillKeyboardItemVisuals?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Starts at its target, so a card that is selected
    // on first composition does not animate.
    val progress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )
    val fraction = progress.coerceIn(0f, 1f)
    // Lighter than the panel in every theme: the AMOLED theme turns
    // the surface containers almost black, but not the bright surface.
    val backgroundColor = lerp(
        start = MaterialTheme.colorScheme.surfaceBright,
        stop = MaterialTheme.colorScheme.selectedContainer,
        fraction = fraction,
    )
    val contentColor = lerp(
        start = MaterialTheme.colorScheme.onSurface,
        stop = MaterialTheme.colorScheme.onSelectedContainer,
        fraction = fraction,
    )
    val shape = LerpCornerShape(
        start = MaterialTheme.shapes.large,
        stop = CircleShape,
        fraction = progress,
    )
    Row(
        modifier = modifier
            .clip(shape)
            .background(backgroundColor)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(
                start = 14.dp,
                end = 20.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides contentColor,
        ) {
            if (visuals != null) {
                ItemAvatar(
                    item = item,
                    visuals = visuals,
                )
                Spacer(
                    modifier = Modifier
                        .width(12.dp),
                )
            }
            ItemText(
                modifier = Modifier
                    .weight(1f, fill = false),
                item = item,
            )
        }
    }
}

@Composable
private fun ItemText(
    item: AutofillKeyboardItem,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
    ) {
        Text(
            text = item.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val subtitle = item.subtitle
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = LocalContentColor.current
                    .combineAlpha(MediumEmphasisAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The item's avatar, with the badges of the vault list. */
@Composable
private fun ItemAvatar(
    item: AutofillKeyboardItem,
    visuals: AutofillKeyboardItemVisuals,
) {
    AccountListItemTextIcon(
        icon = visuals.icon,
        accentLight = visuals.accentLight,
        accentDark = visuals.accentDark,
        active = visuals.active,
        favorite = item.favorite,
        reprompt = item.reprompt,
        attachments = visuals.attachments,
    )
}

/**
 * The keys that type a value of the selected item. The key that fits the
 * field is filled. A key never shows its value.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FillKeys(
    keys: List<FillKey>,
    suggested: FillKey?,
    totpToken: TotpToken?,
    onFillKey: (FillKey) -> Unit,
) {
    // Kept across the keys changing, or the width animation gets stuck.
    val interactionSources = remember {
        FillKey.entries.associateWith { MutableInteractionSource() }
    }
    // Three keys share a narrow row: tighter padding leaves their labels room.
    val contentPadding = if (keys.size >= FILL_KEYS_COMPACT_COUNT) {
        FillKeyCompactContentPadding
    } else {
        FillKeyContentPadding
    }
    ButtonGroup(
        overflowIndicator = { menuState ->
            ButtonGroupDefaults.OverflowIndicator(menuState)
        },
        modifier = Modifier
            .fillMaxWidth()
            .height(FillKeysHeight),
    ) {
        keys.forEach { key ->
            val interactionSource = interactionSources.getValue(key)
            customItem(
                buttonGroupContent = {
                    FillKeyButton(
                        modifier = Modifier
                            .weight(1f)
                            .animateWidth(interactionSource)
                            .fillMaxHeight()
                            .testTag(key.testTag),
                        key = key,
                        filled = key == suggested,
                        totpToken = totpToken,
                        contentPadding = contentPadding,
                        interactionSource = interactionSource,
                        onClick = { onFillKey(key) },
                    )
                },
                menuContent = { menuState ->
                    DropdownMenuItem(
                        text = {
                            Text(stringResource(key.label))
                        },
                        onClick = {
                            menuState.dismiss()
                            onFillKey(key)
                        },
                    )
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FillKeyButton(
    key: FillKey,
    filled: Boolean,
    totpToken: TotpToken?,
    contentPadding: PaddingValues,
    interactionSource: MutableInteractionSource,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val content: @Composable RowScope.() -> Unit = {
        FillKeyContent(
            key = key,
            totpToken = totpToken,
        )
    }
    if (filled) {
        Button(
            modifier = modifier,
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    } else {
        FilledTonalButton(
            modifier = modifier,
            onClick = onClick,
            shapes = ButtonDefaults.shapes(),
            contentPadding = contentPadding,
            interactionSource = interactionSource,
            content = content,
        )
    }
}

/** From this many keys on, the keys use [FillKeyCompactContentPadding]. */
private const val FILL_KEYS_COMPACT_COUNT = 3

private val FillKeyContentPadding = ButtonDefaults.ButtonWithIconContentPadding

/** The extra small button's horizontal padding: "Username" fits a third of a phone. */
private val FillKeyCompactContentPadding = PaddingValues(
    horizontal = 12.dp,
    vertical = 8.dp,
)

/** A label shrinks down to this size before it gets an ellipsis, at a large font scale. */
private val FillKeyLabelMinFontSize = 10.sp

private val FillKeyLabelFontSizeStep = 0.5.sp

@Composable
private fun RowScope.FillKeyContent(
    key: FillKey,
    totpToken: TotpToken?,
) {
    Box(
        modifier = Modifier
            .size(ButtonDefaults.IconSize),
        contentAlignment = Alignment.Center,
    ) {
        when (key) {
            FillKey.Username -> FillKeyIcon(Icons.Outlined.Person)
            FillKey.Password -> FillKeyIcon(Icons.Outlined.Password)
            FillKey.Code -> CodeCountdown(totpToken)
        }
    }
    Spacer(
        modifier = Modifier
            .width(ButtonDefaults.IconSpacing),
    )
    // The button's own text style (label large), shrunk to fit one
    // line instead of cut off, for example at a large font scale.
    val textStyle = LocalTextStyle.current
    val autoSize = remember(textStyle.fontSize) {
        val maxFontSize = textStyle.fontSize
            .takeIf { it.isSp && it.value >= FillKeyLabelMinFontSize.value }
            ?: FillKeyLabelMinFontSize
        TextAutoSize.StepBased(
            minFontSize = FillKeyLabelMinFontSize,
            maxFontSize = maxFontSize,
            stepSize = FillKeyLabelFontSizeStep,
        )
    }
    Text(
        modifier = Modifier
            .weight(1f, fill = false),
        text = stringResource(key.label),
        autoSize = autoSize,
        style = textStyle,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun FillKeyIcon(
    imageVector: ImageVector,
) {
    Icon(
        modifier = Modifier
            .size(ButtonDefaults.IconSize),
        imageVector = imageVector,
        contentDescription = null,
    )
}

/**
 * The time left until the code changes, as a ring styled like the
 * TOTP badge. Never shows the code itself.
 */
@Composable
internal fun CodeCountdown(
    totpToken: TotpToken?,
) {
    val progress = if (totpToken != null) {
        val state by produceTotpCode(totpToken)
        state.timeProgressOrNull()
    } else {
        null
    }
    if (progress != null) {
        TotpRemainderRing(
            progress = { progress },
        )
    } else {
        // A counter-based code has no countdown.
        FillKeyIcon(Icons.Outlined.KeyguardTwoFa)
    }
}

private val FillKey.testTag: String
    get() = "kb:fill:" + when (this) {
        FillKey.Username -> "username"
        FillKey.Password -> "password"
        FillKey.Code -> "code"
    }

private val FillKey.label: StringResource
    get() = when (this) {
        FillKey.Username -> Res.string.username
        FillKey.Password -> Res.string.password
        FillKey.Code -> Res.string.autofill_keyboard_key_code
    }
