package com.artemchep.keyguard.feature.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ColorLens
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.AccentColors
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DAccount
import com.artemchep.keyguard.common.model.DProfile
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.PutAccountColorById
import com.artemchep.keyguard.common.usecase.PutAccountNameById
import com.artemchep.keyguard.feature.colorpicker.ColorPickerRoute
import com.artemchep.keyguard.feature.colorpicker.createColorPickerDialogIntent
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.detail.DetailBinding
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_action_change_color_title
import com.artemchep.keyguard.res.account_action_change_name_title
import com.artemchep.keyguard.res.account_name
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.iconSmall
import com.artemchep.keyguard.ui.theme.isDark
import com.artemchep.keyguard.ui.theme.toColor
import org.jetbrains.compose.resources.StringResource

internal fun RememberStateFlowScope.openWebVaultAction(account: DAccount?): (() -> Unit)? {
    val url = account?.webVaultUrl ?: return null
    return { navigate(NavigationIntent.NavigateToBrowser(url)) }
}

internal fun DetailBinding.accountTextEditAction(
    id: String,
    title: StringResource,
    label: StringResource,
    value: String,
    confirmations: ConfirmationRouteFactory,
    save: (String) -> IO<Unit>,
) = FlatItemAction(
    id = id,
    icon = Icons.Outlined.Edit,
    title = title.wrap(),
    onClick = onClick {
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmations,
            icon = icon(Icons.Outlined.Edit),
            item = ConfirmationRoute.Args.Item.StringItem(
                key = "name",
                title = translate(label),
                value = value,
                canBeEmpty = true,
            ),
            title = translate(title),
        ) { text ->
            save(text).launchIn(appScope)
        }
        navigate(intent)
    },
)

internal fun accountEditActions(
    scope: DetailBinding,
    profile: DProfile,
    confirmationRouteFactory: ConfirmationRouteFactory,
    putAccountNameById: PutAccountNameById,
    putAccountColorById: PutAccountColorById,
): List<FlatItemAction> {
    val accountId = AccountId(profile.accountId)
    val changeName = scope.accountTextEditAction(
        id = "account.name.edit",
        title = Res.string.account_action_change_name_title,
        label = Res.string.account_name,
        value = profile.name,
        confirmations = confirmationRouteFactory,
    ) { name -> putAccountNameById(mapOf(accountId to name)) }
    val changeColor = FlatItemAction(
        id = "account.name.editColor",
        leading = iconSmall(Icons.Outlined.Edit, Icons.Outlined.ColorLens),
        trailing = { AccountColorSwatch(profile.accentColor) },
        title = Res.string.account_action_change_color_title.wrap(),
        onClick = {
            val intent = scope.createColorPickerDialogIntent(
                args = ColorPickerRoute.Args(color = profile.accentColor.dark),
            ) { color ->
                scope.runIfCurrent {
                    putAccountColorById(mapOf(accountId to color)).launchIn(scope.appScope)
                }
            }
            scope.navigate(intent)
        },
    )
    return listOf(changeName, changeColor)
}

@Composable
private fun AccountColorSwatch(colors: AccentColors) {
    val color = if (MaterialTheme.colorScheme.isDark) colors.dark else colors.light
    Box(Modifier.size(24.dp).background(color.toColor(), CircleShape))
}

internal suspend fun accountNameItem(
    scope: RememberStateFlowScope,
    name: String,
    copyText: CopyText,
): VaultViewItem.Value = VaultViewItem.Value(
    id = AccountItemIds.NAME,
    title = scope.translate(Res.string.account_name),
    value = name,
    dropdown = buildContextItems {
        section {
            this += copyText.FlatItemAction(
                id = "account.name.copy",
                title = Res.string.copy.wrap(),
                value = name,
            )
        }
        section {
            this += LargeTypeRoute.showInLargeTypeActionOrNull(
                translator = scope,
                text = name,
                navigate = scope::navigate,
            )
            this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                translator = scope,
                text = name,
                navigate = scope::navigate,
            )
        }
    },
)
