package com.artemchep.keyguard.feature.auth

import com.artemchep.keyguard.feature.entryicon.rememberEntryImageBitmap
import com.artemchep.keyguard.feature.entryicon.EntryImageView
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeVaultHero
import com.artemchep.keyguard.feature.detail.detailRows
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.KeyguardDropdownMenu
import com.artemchep.keyguard.ui.OptionallyKeepScreenOnEffect
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.button.TooltipIconButton
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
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
    val overview = content?.rememberOverview()
    // A fallback username without an email row must be readable in full.
    val separateIdentity = LocalDensity.current.fontScale >= 1.5f || content?.needsFullIdentity(overview) == true
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            BoxWithConstraints {
                val compact = maxWidth < 480.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                LargeToolbar(
                    title = {
                        if (separateIdentity || state.content is AccountViewState.Content.NotFound) {
                            Text(stringResource(Res.string.account))
                        } else {
                            AccountViewTitle(state)
                        }
                    },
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
        val data = when (val body = state.content) {
            AccountViewState.Content.Skeleton -> {
                item("account_loading") { AccountSyncPlaceholder() }
                skeletonItems(avatar = SkeletonItemAvatar.SMALL)
                return@ScaffoldLazyColumn
            }
            AccountViewState.Content.NotFound -> {
                item("missing") {
                    EmptyView(
                        icon = { Icon(Icons.Outlined.PersonOff, null) },
                        text = { Text(stringResource(Res.string.account_not_found_title)) },
                    )
                }
                return@ScaffoldLazyColumn
            }
            is AccountViewState.Content.Data -> body
        }
        if (separateIdentity) {
            item(key = "account_identity") {
                AccountViewTitle(
                    state = state,
                    modifier = Modifier.padding(horizontal = Dimens.contentPadding, vertical = 8.dp),
                    wrap = true,
                )
            }
        }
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
            detailRows(data.items, data.version) {
                AccountRow(it)
            }
        }
        if (betaLabel != null) {
            item(key = betaLabel.id) { AccountRow(betaLabel) }
        }
    }
}

private fun AccountViewState.Content.Data.needsFullIdentity(overview: AccountOverview?): Boolean =
    overview?.email == null && sync?.subtitle != null && sync.subtitle == headerName

@Composable
private fun AccountViewState.Content.Data.rememberOverview(): AccountOverview? {
    if (nativeHero == null && sync == null) return null
    return remember(version, data.type, items) { accountOverview(data.type, items) }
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
        TooltipIconButton(icon, label, onClick)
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
    modifier: Modifier = Modifier,
    wrap: Boolean = false,
) = Row(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val header = state.toAccountViewHeaderState()
    val avatarByHost = wrap && header.host != null
    if (!avatarByHost) AccountAvatar(header)
    val actions = header.nameActions
    var expanded by remember(header.name) { mutableStateOf(false) }
    Column(
        modifier = if (actions.isNotEmpty()) {
            Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(Res.string.more_actions),
                ) { expanded = true }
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
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (avatarByHost) AccountAvatar(header)
                header.host?.let { host ->
                    Text(
                        text = host,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = if (wrap) Int.MAX_VALUE else 1,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    modifier = Modifier.weight(1f, fill = false),
                    text = header.name.orEmpty(),
                    style = MaterialTheme.typography.titleMedium,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = if (wrap) Int.MAX_VALUE else 1,
                )
                if (actions.isNotEmpty()) {
                    Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(20.dp))
                }
            }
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
private fun AccountAvatar(header: AccountViewHeaderState) {
    val shimmerColor = LocalContentColor.current
        .combineAlpha(DisabledEmphasisAlpha)

    Avatar {
        val imageRes = header.logoImageRes
        val image = header.icons.effective?.let { rememberEntryImageBitmap(it) }
        if (image != null) {
            EntryImageView(image, Modifier.fillMaxSize())
        } else if (imageRes != null) {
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
}

@Composable
private fun AccountSyncPlaceholder() {
    val loading = stringResource(Res.string.loading)
    FlatSurfaceExpressive(
        modifier = Modifier.padding(bottom = 8.dp).clearAndSetSemantics { contentDescription = loading },
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            SkeletonText(Modifier.width(88.dp).height(28.dp))
            Spacer(Modifier.height(8.dp))
            SkeletonText(Modifier.width(156.dp), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun TitlePlaceholder(fraction: Float, style: TextStyle) {
    Box(Modifier.widthIn(max = 560.dp).height(IntrinsicSize.Min)) {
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

@Preview
@Composable
private fun AccountViewPreview() {
    WizardPreview {
        val account = DAccount(
            id = AccountId("preview"),
            type = AccountType.BITWARDEN,
            host = "vault.example.org",
            username = "alex@example.org",
            webVaultUrl = null,
            localVaultUrl = null,
        )
        val data = AccountViewState.Content.Data(
            data = account,
            items = listOf(
                VaultViewItem.Action(AccountItemIds.CIPHERS, title = stringResource(Res.string.items), counter = 124),
                VaultViewItem.Action(AccountItemIds.FOLDERS, title = stringResource(Res.string.folders), counter = 8),
            ),
            actions = emptyList(),
            onOpenWebVault = {},
            sync = AccountSyncState(AccountSyncState.Status.New, null, null, onSync = {}),
        )
        AccountViewScreen(AccountViewState(data))
    }
}
