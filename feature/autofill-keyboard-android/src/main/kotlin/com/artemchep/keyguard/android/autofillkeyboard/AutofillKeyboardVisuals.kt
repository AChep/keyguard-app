package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardItem
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemIcon
import com.artemchep.keyguard.ui.theme.toColor

/** Which icons the user wants to load for the items. */
internal data class AutofillKeyboardIconSettings(
    val appIcons: Boolean,
    val websiteIcons: Boolean,
)

/**
 * How an item of the strip looks. The [totpToken] only drives the
 * countdown of the Code key; its code is never drawn.
 */
@Immutable
internal data class AutofillKeyboardItemVisuals(
    val icon: VaultItemIcon,
    val accentLight: Color,
    val accentDark: Color,
    /** The item belongs to a synced account. */
    val active: Boolean,
    val attachments: Boolean,
    val totpToken: TotpToken?,
)

internal val DSecret.itemRef: ItemRef
    get() = ItemRef(
        accountId = accountId,
        cipherId = id,
    )

/** The item without any of its values, for the pure state. */
internal fun DSecret.toAutofillKeyboardItem(): AutofillKeyboardItem = AutofillKeyboardItem(
    ref = itemRef,
    title = name,
    subtitle = login?.username.orEmpty(),
    favorite = favorite,
    reprompt = reprompt,
    fields = toAutofillKeyboardFields(),
)

internal fun DSecret.toAutofillKeyboardItemVisuals(
    iconSettings: AutofillKeyboardIconSettings,
): AutofillKeyboardItemVisuals = AutofillKeyboardItemVisuals(
    icon = toVaultItemIcon(
        appIcons = iconSettings.appIcons,
        websiteIcons = iconSettings.websiteIcons,
    ),
    accentLight = accentLight.toColor(),
    accentDark = accentDark.toColor(),
    active = service.remote != null,
    attachments = attachments.isNotEmpty(),
    totpToken = login?.totp?.token,
)
