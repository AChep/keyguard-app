package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.BarcodeImageFormat
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.auth.common.util.REGEX_EMAIL
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.barcodetype.createBarcodeTypeHistoryKey
import com.artemchep.keyguard.feature.emailleak.EmailLeakRoute
import com.artemchep.keyguard.feature.favicon.GravatarUrl
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.passwordleak.PasswordLeakRoute
import com.artemchep.keyguard.feature.send.action.createSendActionOrNull
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItemBuilder
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import kotlinx.coroutines.flow.StateFlow

internal suspend fun RememberStateFlowScope.create(
    copy: CopyText,
    cryptoGenerator: CryptoGenerator,
    cipherLocalId: String,
    id: String,
    accountId: AccountId,
    title: String?,
    value: String,
    shortcut: KeyShortcut? = null,
    visibility: Visibility = Visibility(),
    badge: VaultViewItem.Value.Badge? = null,
    badge2: List<StateFlow<VaultViewItem.Value.Badge?>> = emptyList(),
    label: String? = null,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    verify: ((() -> Unit) -> Unit)? = null,
    onBuildActions: (ContextItemBuilder.() -> Unit)? = null,
    copyTitle: TextHolder = Res.string.copy.wrap(),
    copyType: CopyText.Type = CopyText.Type.VALUE,
    maxLines: Int = 64,
    password: Boolean = false,
    username: Boolean = false,
    monospace: Boolean = false,
    colorize: Boolean = false,
    elevated: Boolean = false,
    barcodeValue: String = value,
    onBuildTrailingActions: (ContextItemBuilder.() -> Unit)? = null,
    reference: VaultViewItem.Value.Reference? = null,
    avatar: StateFlow<GravatarUrl?>? = null,
): VaultViewItem.Value {
    val dropdown = if (!visibility.hidden) {
        buildContextItems {
            section {
                this += copy.FlatItemAction(
                    id = "cipher.value.$id.copy",
                    title = copyTitle,
                    value = value,
                    shortcut = shortcut,
                    hidden = visibility.concealed,
                    type = copyType,
                )
            }
            onBuildActions?.let { section(block = it) }
            section {
                presentationActions(
                    scope = this@create,
                    value = value,
                    colorize = colorize,
                    barcodeValue = barcodeValue,
                    historyKey = createBarcodeTypeHistoryKey(
                        cryptoGenerator = cryptoGenerator,
                        cipherLocalId = cipherLocalId,
                        value = barcodeValue,
                    ),
                )
            }
            section {
                breachActions(this@create, accountId, value, username, password)
            }
            onBuildTrailingActions?.let { section(block = it) }
        }
    } else {
        emptyList()
    }
    return VaultViewItem.Value(
        id = id,
        elevation = if (elevated) 1.dp else 0.dp,
        title = title,
        value = if (visibility.hidden) "" else value,
        maxLines = maxLines,
        visibility = visibility,
        monospace = monospace,
        colorize = colorize,
        leading = leading,
        trailing = trailing,
        badge = badge,
        badge2 = badge2,
        label = label,
        dropdown = dropdown.verify(verify),
        reference = reference,
        avatar = avatar,
    )
}

/**
 * Shows the [value] in large type or as a barcode, and shares it. A Send of it gets
 * the [sendName]. The picked barcode type is remembered only with a [historyKey].
 */
internal suspend fun ContextItemBuilder.presentationActions(
    scope: RememberStateFlowScope,
    value: String,
    colorize: Boolean = false,
    barcodeValue: String = value,
    historyKey: String? = null,
    sendName: String = "",
) {
    this += LargeTypeRoute.showInLargeTypeActionOrNull(
        translator = scope,
        text = value,
        colorize = colorize,
        navigate = scope::navigate,
    )
    this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
        translator = scope,
        text = value,
        colorize = colorize,
        navigate = scope::navigate,
    )
    this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
        translator = scope,
        data = barcodeValue,
        // Shows the value next to a barcode that encodes it differently.
        text = value.takeIf { barcodeValue != value },
        format = BarcodeImageFormat.QR_CODE,
        historyKey = historyKey,
        navigate = scope::navigate,
    )
    this += createShareAction(
        translator = scope,
        text = value,
        navigate = scope::navigate,
    )
    this += createSendActionOrNull(
        translator = scope,
        name = sendName,
        text = value,
        navigate = scope::navigate,
    )
}

private suspend fun ContextItemBuilder.breachActions(
    scope: RememberStateFlowScope,
    accountId: AccountId,
    value: String,
    username: Boolean,
    password: Boolean,
) {
    val isEmail = REGEX_EMAIL.matches(value)
    if (isEmail) {
        this += EmailLeakRoute.checkBreachesEmailActionOrNull(
            translator = scope,
            accountId = accountId,
            email = value,
            navigate = scope::navigate,
        )
    } else if (username) {
        this += EmailLeakRoute.checkBreachesUsernameActionOrNull(
            translator = scope,
            accountId = accountId,
            username = value,
            navigate = scope::navigate,
        )
    } else if (password) {
        this += PasswordLeakRoute.checkBreachesPasswordAction(
            translator = scope,
            password = value,
            navigate = scope::navigate,
        )
    }
}

internal suspend fun RememberStateFlowScope.createExpDate(
    copy: CopyText,
    id: String,
    title: String?,
    month: String?,
    year: String?,
    elevated: Boolean = false,
): VaultViewItem {
    val monthFormatted = month ?: "mm"
    val yearFormatted = year ?: "yyyy"
    // Compose the value of a date, raw value
    // doesn't contain the / symbol because it
    // usually is inserted automatically.
    val valueRaw = kotlin.run {
        val monthCopy = monthFormatted.takeLast(2).padStart(2, '0')
        val yearCopy = yearFormatted.takeLast(2)
        "$monthCopy$yearCopy"
    }
    val valueFormatted = "$monthFormatted/$yearFormatted"

    val dropdown = buildContextItems {
        section {
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyRaw",
                title = Res.string.copy.wrap(),
                value = valueRaw,
            )
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyMonth",
                title = Res.string.copy_expiration_month.wrap(),
                value = month,
                type = CopyText.Type.CARD_EXP_MONTH,
            )
            this += copy.FlatItemAction(
                id = "cipher.expDate.$id.copyYear",
                title = Res.string.copy_expiration_year.wrap(),
                value = year,
                type = CopyText.Type.CARD_EXP_YEAR,
            )
        }
    }
    return VaultViewItem.Value(
        id = id,
        elevation = if (elevated) 1.dp else 0.dp,
        title = title,
        value = valueFormatted,
        monospace = false,
        colorize = false,
        leading = null,
        badge = null,
        badge2 = emptyList(),
        dropdown = dropdown,
    )
}
