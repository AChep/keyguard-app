package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.home.settings.accounts.model.AddAccountOption
import com.artemchep.keyguard.feature.home.settings.accounts.model.addableAccountOptions
import com.artemchep.keyguard.feature.home.settings.accounts.model.groups
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.onboarding.OnboardingScreenContent
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.addaccount_promo_features
import com.artemchep.keyguard.res.addaccount_promo_title
import com.artemchep.keyguard.res.addaccount_vaults_sync_text
import com.artemchep.keyguard.ui.BetaBadge
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AddAccountView(
    modifier: Modifier = Modifier,
    onClick: ((AddAccountOption) -> Unit)?,
) {
    Column(
        modifier = modifier,
    ) {
        Text(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding),
            text = stringResource(Res.string.addaccount_promo_title),
            style = MaterialTheme.typography.titleMediumEmphasized,
        )
        Section(
            divider = false,
        )

        val updatedOnClick by rememberUpdatedState(onClick)
        // A gap between Keyguard's own vaults and the other providers.
        addableAccountOptions().groups().forEachIndexed { groupIndex, entries ->
            if (groupIndex > 0) {
                Section(
                    divider = false,
                )
            }
            ItemGroup {
                entries.forEach { option ->
                    item(option) {
                        AddAccountItem(
                            option = option,
                            onClick = updatedOnClick,
                        )
                    }
                }
            }
            if (entries.any { it.nativeType != null }) {
                AddAccountVaultsNote()
            }
        }
        Spacer(
            modifier = Modifier
                .height(32.dp),
        )
        AddAccountFooter()
    }
}

/** An option of [AddAccountView]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AddAccountItem(
    option: AddAccountOption,
    onClick: ((AddAccountOption) -> Unit)?,
) {
    FlatItemSimpleExpressive(
        elevation = 1.dp,
        title = {
            Text(
                text = textResource(option.title),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        text = {
            Text(
                text = stringResource(option.descriptionRes),
            )
        },
        trailing = {
            if (option.beta) {
                BetaBadge()
                Spacer(
                    modifier = Modifier
                        .width(16.dp),
                )
            }
            ChevronIcon()
        },
        leading = {
            Icon(
                imageVector = option.icon,
                contentDescription = null,
            )
        },
        onClick = {
            onClick?.invoke(option)
        },
        enabled = onClick != null,
    )
}

/** Under Keyguard's own vaults: how they sync. */
@Composable
private fun AddAccountVaultsNote() {
    Text(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding)
            .padding(top = 8.dp),
        text = stringResource(Res.string.addaccount_vaults_sync_text),
        style = MaterialTheme.typography.bodySmall,
        color = LocalContentColor.current
            .combineAlpha(alpha = MediumEmphasisAlpha),
    )
}

/** What the app does, under the options of [AddAccountView]. */
@Composable
private fun ColumnScope.AddAccountFooter() {
    Icon(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding),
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
            .padding(horizontal = Dimens.textHorizontalPadding),
        text = stringResource(Res.string.addaccount_promo_features),
        style = MaterialTheme.typography.bodyMedium,
        color = LocalContentColor.current
            .combineAlpha(alpha = MediumEmphasisAlpha),
    )
    Spacer(
        modifier = Modifier
            .height(16.dp),
    )
    OnboardingScreenContent()
}
