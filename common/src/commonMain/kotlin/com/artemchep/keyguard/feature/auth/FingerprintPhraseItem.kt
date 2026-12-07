package com.artemchep.keyguard.feature.auth

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material3.Icon
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.res.fingerprint_phrase
import com.artemchep.keyguard.res.fingerprint_phrase_help_title
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.ChevronIcon

/**
 * Returns a Bitwarden fingerprint phrase as a value row, with the actions
 * to copy it, show it in large type and learn what it is. The ids of the
 * actions start with [actionIdPrefix].
 */
suspend fun RememberStateFlowScope.fingerprintPhraseItem(
    id: String,
    actionIdPrefix: String,
    fingerprint: String,
    copyText: CopyText,
): VaultViewItem.Value = VaultViewItem.Value(
    id = id,
    title = translate(Res.string.fingerprint_phrase),
    value = fingerprint,
    monospace = true,
    colorize = true,
    leading = {
        Icon(Icons.Outlined.Fingerprint, null)
    },
    dropdown = buildContextItems {
        section {
            this += copyText.FlatItemAction(
                id = "$actionIdPrefix.copy",
                title = Res.string.copy.wrap(),
                value = fingerprint,
            )
        }
        section {
            this += LargeTypeRoute.showInLargeTypeActionOrNull(
                translator = this@fingerprintPhraseItem,
                text = fingerprint,
                colorize = true,
                navigate = this@fingerprintPhraseItem::navigate,
            )
            this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                translator = this@fingerprintPhraseItem,
                text = fingerprint,
                colorize = true,
                navigate = this@fingerprintPhraseItem::navigate,
            )
        }
        section {
            this += FlatItemAction(
                id = "$actionIdPrefix.help",
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                title = Res.string.fingerprint_phrase_help_title.wrap(),
                trailing = {
                    ChevronIcon()
                },
                onClick = {
                    val url = "https://bitwarden.com/help/fingerprint-phrase/"
                    val intent = NavigationIntent.NavigateToBrowser(url)
                    navigate(intent)
                },
            )
        }
    },
)
