package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHero
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionallyKeepScreenOnEffect
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.tooltip.Tooltip
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun AccountViewScreen(
    accountId: AccountId,
) {
    OptionallyKeepScreenOnEffect()

    val state = accountState(accountId)
    AccountViewScreen(
        state = state,
    )
}

@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalMaterialApi::class,
)
@Composable
fun AccountViewScreen(
    state: AccountViewState,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val content = state.content as? AccountViewState.Content.Data
    val betaLabel = content?.betaLabel()
    val overview = if (content != null && (content.nativeHero != null || content.sync != null)) {
        remember(content.data.type, content.items) { accountOverview(content.data.type, content.items) }
    } else {
        null
    }
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            BoxWithConstraints {
                val compact = maxWidth < 360.dp * LocalDensity.current.fontScale
                LargeToolbar(
                    title = { AccountViewTitle(state) },
                    navigationIcon = { NavigationIcon() },
                    actions = {
                        val data = content ?: return@LargeToolbar
                        data.onOpenWebVault?.let {
                            LaunchVaultButton(stringResource(Res.string.web_vault), compact, it)
                        }
                        data.onOpenLocalVault?.let {
                            LaunchVaultButton(stringResource(Res.string.local_vault), compact, it)
                        }
                        OptionsButton(actions = data.actions)
                    },
                    scrollBehavior = scrollBehavior,
                )
            }
        },
    ) {
        val data = content ?: return@ScaffoldLazyColumn
        val nativeHero = data.nativeHero
        if (nativeHero != null) {
            item(key = "native_hero") {
                NativeVaultHero(
                    modifier = Modifier
                        .padding(bottom = 8.dp),
                    state = nativeHero,
                )
            }
        }
        if (overview != null) {
            accountOverview(data, overview)
        } else {
            items(data.items, key = { it.id }) {
                AccountRow(it)
            }
        }
        if (betaLabel != null) {
            item(key = betaLabel.id) { AccountRow(betaLabel) }
        }
    }
}

@Composable
fun AccountViewState.Content.Data.betaLabel(): VaultViewItem.Label? {
    if (!data.type.beta) return null
    return VaultViewItem.Label(
        id = "account.beta",
        text = AnnotatedString(stringResource(Res.string.ready_status_beta_text)),
    )
}

@Composable
fun rememberAccountViewFabState(
    state: AccountViewState,
): State<FabState?> {
    val primaryAction = AccountViewState.content.data.primaryAction.getOrNull(state)
    val fabOnClick = primaryAction?.onClick
    val fabState = if (fabOnClick != null) {
        FabState(
            onClick = fabOnClick,
            model = null,
        )
    } else {
        null
    }
    return rememberUpdatedState(newValue = fabState)
}

@Composable
private fun LaunchVaultButton(
    label: String,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val icon = Icons.AutoMirrored.Outlined.Launch
    if (compact) {
        Tooltip(valueOrNull = label, tooltip = { Text(it) }) {
            IconButton(onClick = onClick) {
                Icon(icon, contentDescription = label)
            }
        }
    } else {
        TextButton(onClick = onClick) {
            Icon(icon, contentDescription = null)
            Spacer(Modifier.width(Dimens.buttonIconPadding))
            Text(label)
        }
    }
}

@Composable
private fun AccountViewTitle(
    state: AccountViewState,
) = Row(
    verticalAlignment = Alignment.CenterVertically,
) {
    val header = state.toAccountViewHeaderState()
    val shimmerColor = LocalContentColor.current
        .combineAlpha(DisabledEmphasisAlpha)

    Avatar {
        val imageRes = header.logoImageRes
        if (imageRes != null) {
            Image(
                modifier = Modifier
                    .fillMaxSize(),
                painter = painterResource(imageRes),
                contentDescription = null,
            )
        } else {
            Box(
                modifier = Modifier
                    .shimmer()
                    .fillMaxSize()
                    .background(shimmerColor),
            )
        }
    }
    Spacer(
        modifier = Modifier
            .width(16.dp),
    )
    val actions = header.nameActions
    var expanded by remember(header.name) { mutableStateOf(false) }
    Column(
        modifier = if (actions.isNotEmpty()) {
            Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(onClickLabel = stringResource(Res.string.more_actions)) { expanded = true }
                .heightIn(min = 48.dp)
        } else {
            Modifier
        },
        verticalArrangement = Arrangement.Center,
    ) {
        if (header.isLoading) {
            TitlePlaceholder(0.28f, MaterialTheme.typography.labelSmall)
            Spacer(Modifier.height(4.dp))
            TitlePlaceholder(0.45f, MaterialTheme.typography.titleMedium)
        } else {
            Text(
                text = header.host.orEmpty(),
                style = MaterialTheme.typography.labelSmall,
                color = LocalContentColor.current.combineAlpha(MediumEmphasisAlpha),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                softWrap = false,
            )
            Text(
                text = header.name.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
            )
            if (actions.isNotEmpty()) {
                KeyguardDropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                ) {
                    actions.forEach { DropdownMenuItemFlat(action = it) }
                }
            }
        }
    }
}

@Composable
private fun TitlePlaceholder(fraction: Float, style: TextStyle) {
    Box(Modifier.height(IntrinsicSize.Min)) {
        Box(
            Modifier
                .shimmer()
                .fillMaxHeight()
                .fillMaxWidth(fraction)
                .clip(MaterialTheme.shapes.medium)
                .background(LocalContentColor.current.combineAlpha(DisabledEmphasisAlpha)),
        )
        Text("", style = style)
    }
}
