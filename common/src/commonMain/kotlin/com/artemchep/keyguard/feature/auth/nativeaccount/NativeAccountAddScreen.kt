package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardRelayItem
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.platform.isPortable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.add
import com.artemchep.keyguard.res.addnative_guide_action
import com.artemchep.keyguard.res.addnative_portable_copy_text
import com.artemchep.keyguard.res.addnative_portable_copy_title
import com.artemchep.keyguard.res.addnative_private_header_title
import com.artemchep.keyguard.res.addnative_private_text
import com.artemchep.keyguard.res.addnative_shared_header_title
import com.artemchep.keyguard.res.addnative_shared_text
import com.artemchep.keyguard.res.generic_name
import com.artemchep.keyguard.res.native_pair_invited_title
import com.artemchep.keyguard.res.native_pair_join_title
import com.artemchep.keyguard.res.native_pair_recover_title
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.InfoParagraph
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.skeleton.SkeletonTextField
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun NativeAccountAddScreen(type: NativeAccountToken.Type) {
    val loadableState = produceNativeAccountAddScreenState(type)
    NativeAccountAddContent(
        type = type,
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NativeAccountAddContent(
    type: NativeAccountToken.Type,
    loadableState: Loadable<NativeAccountAddState>,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(type.headerTitleRes),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = run {
            val fabState = FabState(
                onClick = loadableState.getOrNull()?.onAddClick,
                model = null,
            )
            rememberUpdatedState(newValue = fabState)
        },
        floatingActionButton = {
            NativeAccountAddFab(
                isLoading = loadableState.getOrNull()?.isLoading == true,
            )
        },
    ) {
        LinkedVaultEntry()
        NativeVaultStage(
            modifier = Modifier
                .padding(bottom = 16.dp),
            type = type,
            relayStorage = loadableState.getOrNull()?.relayStorage == true,
        )
        val contentModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.fieldHorizontalPadding)
        loadableState.fold(
            ifLoading = {
                SkeletonTextField(
                    modifier = contentModifier,
                )
            },
            ifOk = { state ->
                NativeAccountAddFields(type = type, state = state, nameModifier = contentModifier)
            },
        )
    }
}

@Composable
private fun NativeAccountAddFields(
    type: NativeAccountToken.Type,
    state: NativeAccountAddState,
    nameModifier: Modifier,
) {
    FlatTextField(
        modifier = nameModifier,
        label = stringResource(Res.string.generic_name),
        value = state.name,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
        ),
    )
    NativeAccountTypeText(type = type, onGuideClick = state.onGuideClick)
    Spacer(Modifier.height(16.dp))
    KeyguardRelayItem(name = state.relayName, onClick = state.onRelaySettings)
    NativeAccountJoinButtons(type = type, state = state)
    NativeAccountPortableNote()
}

/** What the new account's type means; it never changes once the account is made. */
@Composable
private fun NativeAccountTypeText(
    type: NativeAccountToken.Type,
    onGuideClick: () -> Unit,
) {
    Spacer(
        modifier = Modifier
            .height(8.dp),
    )
    Text(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding),
        text = stringResource(type.textRes),
        style = MaterialTheme.typography.bodyMedium,
        color = LocalContentColor.current
            .combineAlpha(alpha = MediumEmphasisAlpha),
    )
    TextButton(
        modifier = Modifier
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        onClick = onGuideClick,
    ) {
        Icon(
            modifier = Modifier.size(18.dp),
            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(Dimens.buttonIconPadding))
        Text(
            text = stringResource(Res.string.addnative_guide_action),
        )
    }
}

/**
 * Beside making a new account: add one that is on another device and, to a shareable
 * account, join as an invited person or recover with a kit.
 */
@Composable
private fun NativeAccountJoinButtons(
    type: NativeAccountToken.Type,
    state: NativeAccountAddState,
) {
    NativeAccountJoinButton(
        text = stringResource(Res.string.native_pair_join_title),
        actions = state.joinActions,
    )
    if (type == NativeAccountToken.Type.Shareable) {
        NativeAccountJoinButton(
            text = stringResource(Res.string.native_pair_invited_title),
            onClick = state.onJoinInvitedClick,
            top = 0.dp,
        )
        NativeAccountJoinButton(
            text = stringResource(Res.string.native_pair_recover_title),
            onClick = state.onRecoverClick,
            top = 0.dp,
        )
    }
}

/** One way in beside making a new account: a click runs [onClick], or opens the popup of [actions]. */
@Composable
private fun NativeAccountJoinButton(
    text: String,
    onClick: (() -> Unit)? = null,
    actions: List<ContextItem> = emptyList(),
    top: Dp = 16.dp,
) {
    Spacer(
        modifier = Modifier
            .height(top),
    )
    NativeActionMenu(
        modifier = Modifier
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        onClick = onClick,
        actions = actions,
    ) { open ->
        TextButton(
            enabled = onClick != null || actions.isNotEmpty(),
            onClick = open,
        ) {
            Text(
                text = text,
            )
        }
    }
}

/**
 * Only in the portable app: the device's identity is in the vault, so a copied app folder acts as
 * the same device.
 */
@Composable
private fun NativeAccountPortableNote() {
    if (!isPortable) return
    InfoNote(modifier = Modifier.padding(top = 32.dp)) {
        InfoParagraph(
            title = stringResource(Res.string.addnative_portable_copy_title),
            text = stringResource(Res.string.addnative_portable_copy_text),
        )
    }
}

@Composable
private fun FabScope.NativeAccountAddFab(isLoading: Boolean) {
    DefaultFab(
        icon = {
            Crossfade(
                modifier = Modifier
                    .size(24.dp),
                targetState = isLoading,
            ) { loading ->
                if (loading) {
                    KeyguardLoadingIndicator()
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                    )
                }
            }
        },
        text = {
            Text(
                text = stringResource(Res.string.add),
            )
        },
    )
}

private val NativeAccountToken.Type.headerTitleRes: StringResource
    get() = when (this) {
        NativeAccountToken.Type.Private -> Res.string.addnative_private_header_title
        NativeAccountToken.Type.Shareable -> Res.string.addnative_shared_header_title
    }

private val NativeAccountToken.Type.textRes: StringResource
    get() = when (this) {
        NativeAccountToken.Type.Private -> Res.string.addnative_private_text
        NativeAccountToken.Type.Shareable -> Res.string.addnative_shared_text
    }

@Preview
@Composable
private fun NativeAccountAddPrivatePreview() {
    WizardPreview {
        NativeAccountAddContent(NativeAccountToken.Type.Private, previewState(relayStorage = false))
    }
}

@Preview
@Composable
private fun NativeAccountAddSharedRelayPreview() {
    WizardPreview {
        NativeAccountAddContent(NativeAccountToken.Type.Shareable, previewState(relayStorage = true))
    }
}

private fun previewState(relayStorage: Boolean) = Loadable.Ok(
    NativeAccountAddState(
        name = TextFieldModel(text = "Alice", onChange = {}),
        relayStorage = relayStorage,
        relayName = "relay.example.org",
        onRelaySettings = {},
        onGuideClick = {},
        onAddClick = {},
        joinActions = pairingMethodActions {},
        onJoinInvitedClick = {},
        onRecoverClick = {},
    ),
)
