package com.artemchep.keyguard.feature.home.vault.screen

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.LinkInfo
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPrivateKeyArmored
import com.artemchep.keyguard.common.service.gpgagent.getGpgAgentPublicKeyArmored
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.interceptKeyEvents
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.interceptVaultShortcuts(details: Flow<VaultDetail?>) {
    interceptKeyEvents(
        KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true) to
            details.map { it?.access?.primaryCopyAction() },
        KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true, isShiftPressed = true) to
            details.map { it?.access?.secretCopyAction() },
        KeyShortcut(GlobalShortcutKey.C, isCtrlPressed = true, isAltPressed = true) to
            details.map { it?.access?.codeCopyAction() },
        KeyShortcut(GlobalShortcutKey.F, isCtrlPressed = true, isShiftPressed = true) to
            details.flatMapLatest { it?.websiteShortcut() ?: flowOf(null) },
        KeyShortcut(GlobalShortcutKey.R, isCtrlPressed = true) to
            details.map { detail -> detail?.access?.let { it::toggleReveal } },
        KeyShortcut(GlobalShortcutKey.E, isCtrlPressed = true) to
            details.map { it?.actions?.edit },
        KeyShortcut(GlobalShortcutKey.Delete) to
            details.map { it?.actions?.let { actions -> (actions.trash ?: actions.delete)?.onClick } },
        KeyShortcut(GlobalShortcutKey.Delete, isCtrlPressed = true) to
            details.map { it?.actions?.delete?.onClick },
    )
}

private fun VaultDetailAccess.primaryCopyAction(): (() -> Unit)? {
    val primary = vaultViewPrimaryCopy(cipher) ?: return null
    val copy = binding.copier()
    val perform = { copy.copy(primary.value, primary.secret, primary.type) }
    return {
        if (primary.secret) authorize(perform) else binding.runIfCurrent(perform)
    }
}

private fun VaultDetailAccess.secretCopyAction(): (() -> Unit)? {
    fun pair(
        value: String?,
        type: CopyText.Type,
    ) = value?.takeIf(String::isNotEmpty)?.let { it to type }

    val (value, type) = when {
        cipher.driversLicense != null ->
            pair(cipher.driversLicense.licenseNumber, CopyText.Type.LICENSE_NUMBER)

        cipher.passport != null ->
            pair(cipher.passport.passportNumber, CopyText.Type.PASSPORT_NUMBER)

        hidePasswords -> null

        else -> pair(cipher.login?.password, CopyText.Type.PASSWORD)
            ?: pair(cipher.card?.code, CopyText.Type.CARD_CVV)
            ?: pair(cipher.bankAccount?.pin, CopyText.Type.VALUE)
            ?: pair(cipher.sshKey?.privateKey, CopyText.Type.PRIVATE_KEY)
            ?: pair(cipher.getGpgAgentPrivateKeyArmored(), CopyText.Type.PRIVATE_KEY)
    } ?: return null
    val copy = binding.copier()
    return { authorize { copy.copy(value, true, type) } }
}

private fun VaultDetailAccess.codeCopyAction(): (() -> Unit)? {
    if (hidePasswords || cipher.login?.totp == null) return null
    val copy = binding.copier()
    return { live.copyCode(copy) }
}

private fun VaultDetail.websiteShortcut(): Flow<(() -> Unit)?> = websites.map { uris ->
    val intent = uris.holders.firstNotNullOfOrNull { uri ->
        uri.info.firstNotNullOfOrNull(::linkIntent)
            ?: uri.overrides.firstNotNullOfOrNull { override ->
                override.contentOrException.getOrNull()?.info?.firstNotNullOfOrNull(::linkIntent)
            }
    } ?: return@map null
    return@map {
        if (websites.value === uris && uris.isCurrent()) access.binding.navigate(intent)
    }
}

private fun linkIntent(info: LinkInfo): NavigationIntent? = when {
    info is LinkInfoPlatform.Web -> NavigationIntent.NavigateToBrowser(info.url.toString())

    info is LinkInfoPlatform.Android && CurrentPlatform is Platform.Mobile.Android ->
        NavigationIntent.NavigateToApp(info.packageName)

    else -> null
}

internal data class VaultViewPrimaryCopy(
    val value: String,
    val type: CopyText.Type,
    /**
     * `true` if the value is a secret: it gets copied as
     * sensitive and is protected by the re-prompt.
     */
    val secret: Boolean,
)

/**
 * Picks the value that the Ctrl+C shortcut copies,
 * or `null` if the cipher has none.
 */
internal fun vaultViewPrimaryCopy(cipher: DSecret): VaultViewPrimaryCopy? {
    fun of(
        value: String?,
        type: CopyText.Type,
        secret: Boolean = false,
    ) = value
        ?.takeIf { it.isNotEmpty() }
        ?.let {
            VaultViewPrimaryCopy(
                value = it,
                type = type,
                secret = secret,
            )
        }

    return of(cipher.login?.username, CopyText.Type.USERNAME)
        ?: of(cipher.card?.number, CopyText.Type.CARD_NUMBER, secret = true)
        ?: of(cipher.bankAccount?.accountNumber, CopyText.Type.VALUE, secret = true)
        ?: of(cipher.driversLicense?.licenseNumber, CopyText.Type.LICENSE_NUMBER, secret = true)
        ?: of(cipher.passport?.passportNumber, CopyText.Type.PASSPORT_NUMBER, secret = true)
        ?: of(cipher.identity?.email, CopyText.Type.EMAIL)
        ?: of(cipher.identity?.phone, CopyText.Type.PHONE_NUMBER)
        ?: of(cipher.sshKey?.publicKey, CopyText.Type.PUBLIC_KEY)
        ?: of(cipher.getGpgAgentPublicKeyArmored(), CopyText.Type.PUBLIC_KEY)
        ?: of(cipher.notes, CopyText.Type.VALUE, secret = true)
}
