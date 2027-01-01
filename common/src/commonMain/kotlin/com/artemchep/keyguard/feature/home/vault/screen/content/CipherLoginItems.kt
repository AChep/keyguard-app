package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Password
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.unit.dp
import arrow.core.getOrElse
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.CheckPasswordLeakRequest
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.UsernameVariation
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.common.model.alertScore
import com.artemchep.keyguard.common.model.formatH
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.isSkippedPinCode
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.detail.detailDateLabel
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.verify
import com.artemchep.keyguard.feature.home.vault.search.sort.PasswordSort
import com.artemchep.keyguard.feature.home.vault.watchtower
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.passkeys.PasskeysCredentialViewRoute
import com.artemchep.keyguard.feature.passkeys.passkeyPickAction
import com.artemchep.keyguard.feature.passwordmemory.PasswordMemoryRoute
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.UsernameVariationIcon
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.icons.iconSmall
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/**
 * The login of [cipher]: its username, password, one-time password and
 * passkeys. [hasWiFi] shows the username as the SSID of a Wi-Fi network.
 */
internal fun RememberStateFlowScope.cipherLoginItems(
    context: CipherContentContext,
    cipher: DSecret,
    hasWiFi: Boolean,
) = flow<VaultViewItem> {
    val login = cipher.login ?: return@flow
    emitAll(loginUsernameItems(context, cipher, login, hasWiFi))
    emitAll(loginPasswordItems(context, cipher, login))
    emitAll(loginTotpItems(context, cipher, login))
    context.vault?.loginAlerts?.forEach { emit(it) }
    emitAll(loginPasskeyItems(context, cipher, login))
}

private fun RememberStateFlowScope.loginUsernameItems(
    context: CipherContentContext,
    cipher: DSecret,
    login: DSecret.Login,
    hasWiFi: Boolean,
) = flow<VaultViewItem> {
    val services = context.services
    val display = context.display
    val cipherLoginUsername = login.username ?: return@flow
    val variation = if (hasWiFi) UsernameVariation.SSID else UsernameVariation.of(cipherLoginUsername)
    val avatar = if (variation == UsernameVariation.EMAIL) {
        context.live.avatar(services.avatars, cipherLoginUsername)
    } else {
        null
    }
    val title = if (hasWiFi) {
        translate(Res.string.ssid)
    } else translate(Res.string.username)
    val model = create(
        copy = context.copy,
        cryptoGenerator = services.cryptoGenerator,
        cipherLocalId = cipher.id,
        id = display.id("login.username"),
        accountId = context.account.id,
        title = title,
        value = cipherLoginUsername,
        shortcut = display.shortcut(
            KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
            ),
        ),
        username = !hasWiFi,
        avatar = avatar,
        elevated = true,
        leading = {
            val icon = when (variation) {
                UsernameVariation.SSID -> UsernameVariation2.Ssid
                UsernameVariation.PHONE -> UsernameVariation2.Phone
                UsernameVariation.EMAIL -> UsernameVariation2.Email(avatar?.collectAsState()?.value)
                UsernameVariation.USERNAME -> UsernameVariation2.Username
            }
            UsernameVariationIcon(usernameVariation = icon)
        },
    )
    emit(model)
}

/** The password, its strength and leaks, and how many items reuse it. */
private fun RememberStateFlowScope.loginPasswordItems(
    context: CipherContentContext,
    cipher: DSecret,
    login: DSecret.Login,
) = flow<VaultViewItem> {
    val services = context.services
    val display = context.display
    val secrecy = context.secrecy
    val vault = context.vault
    val cipherLoginPassword = login.password ?: return@flow
    // With the PIN checks off, a PIN password gets neither
    // the strength badge nor the leak lookup.
    val skipPinChecks = secrecy.hasCanNotSeePassword || cipherLoginPassword.isSkippedPinCode(
        checkPinPasswords = vault?.checkPinPasswords ?: true,
    )
    val badges = if (skipPinChecks) {
        emptyList()
    } else {
        val leakCheck = vault?.checkPasswordLeak?.takeUnless { cipher.ignores(DWatchtowerAlertType.PWNED_PASSWORD) }
        context.live.passwordBadges(
            strength = {
                val score = services.getPasswordStrength(cipherLoginPassword).attempt().bind().getOrNull()?.score
                score?.let {
                    VaultViewItem.Value.Badge(text = translate(it.formatH()), score = it.alertScore())
                }
            },
            leak = if (leakCheck != null) {
                {
                    val occurrences = leakCheck(CheckPasswordLeakRequest(cipherLoginPassword))
                        .attempt().bind().getOrElse { 0 }
                    if (occurrences > 0) {
                        VaultViewItem.Value.Badge(text = translate(Res.string.password_pwned_label), score = 0f)
                    } else {
                        null
                    }
                }
            } else {
                null
            },
        )
    }
    val model = create(
        copy = context.copy,
        cryptoGenerator = services.cryptoGenerator,
        cipherLocalId = cipher.id,
        id = display.id("login.password"),
        accountId = context.account.id,
        title = translate(Res.string.password),
        value = cipherLoginPassword,
        shortcut = display.shortcut(
            KeyShortcut(
                GlobalShortcutKey.C,
                isCtrlPressed = true,
                isShiftPressed = true,
            ),
        ),
        verify = secrecy.secretVerify(),
        visibility = secrecy.secretVisibility(),
        password = true,
        monospace = true,
        colorize = true,
        elevated = true,
        badge2 = badges,
        leading = {
            IconBox(main = Icons.Outlined.Password)
        },
        onBuildTrailingActions = {
            this += PasswordMemoryRoute.testPasswordMemoryActionOrNull(
                password = cipherLoginPassword,
                navigate = ::navigate,
            )
        },
    )
    emit(model)

    val reusedPasswords = context.related.reuseCount
    if (!secrecy.hasCanNotSeePassword && reusedPasswords > 1) {
        val vaultRouteFactory = services.vaultRouteFactory
        val reusedPasswordsModel = VaultViewItem.ReusedPassword(
            id = display.id("login.password.reused"),
            count = reusedPasswords,
            onClick = onClick {
                val intent = NavigationIntent.NavigateToRoute(
                    vaultRouteFactory.watchtower(
                        title = translate(Res.string.reused_passwords),
                        subtitle = translate(Res.string.watchtower_header_title),
                        filter = DFilter.ByPasswordValue(cipherLoginPassword),
                        sort = PasswordSort,
                    ),
                )
                navigate(intent)
            },
        )
        emit(reusedPasswordsModel)
    }

    val passwordDate = login.passwordRevisionDate
    if (passwordDate != null) {
        emit(
            detailDateLabel(
                id = display.id("login.password.revision"),
                label = Res.string.vault_view_password_revision_label,
                date = passwordDate,
                formatter = services.dateFormatter,
            ),
        )
    }
}

/** The one-time password, or the value Keyguard can not generate codes from. */
private fun RememberStateFlowScope.loginTotpItems(
    context: CipherContentContext,
    cipher: DSecret,
    login: DSecret.Login,
) = flow<VaultViewItem> {
    val services = context.services
    val display = context.display
    val secrecy = context.secrecy
    if (secrecy.hasCanNotSeePassword) return@flow
    val cipherLoginTotp = login.totp
    if (cipherLoginTotp != null) {
        val codes = flow { emitAll(services.getTotpCode(cipherLoginTotp.token)) }
            .map { result ->
                val code = result.getOrNull()
                    ?: return@map VaultViewItem.Totp.LocalState(failed = true)
                val dropdown = buildContextItems {
                    section {
                        this += context.copy.FlatItemAction(
                            id = display.id("cipher.totp.copyCode"),
                            title = Res.string.copy_otp_code.wrap(),
                            value = code.code,
                        ).verify { context.live.runForCode(code, it) }
                        this += context.copy.FlatItemAction(
                            id = display.id("cipher.totp.copySecret"),
                            leading = iconSmall(Icons.Outlined.ContentCopy, Icons.Outlined.Key),
                            title = Res.string.copy_otp_secret_code.wrap(),
                            value = cipherLoginTotp.token.raw,
                            hidden = true,
                        ).verify(secrecy.verify)
                    }
                    section {
                        this += BarcodeTypeRoute.showInBarcodeTypeActionOrNull(
                            translator = this@loginTotpItems,
                            data = cipherLoginTotp.token.raw,
                            text = translate(Res.string.barcodetype_copy_otp_secret_code_note),
                            disallowFormatSelection = true,
                            navigate = ::navigate,
                        )?.verify(secrecy.verify)
                        this += createShareAction(
                            translator = this@loginTotpItems,
                            text = code.code,
                            navigate = ::navigate,
                        )?.verify { context.live.runForCode(code, it) }
                    }
                }
                VaultViewItem.Totp.LocalState(code = code, dropdown = dropdown)
            }
        val localStateFlow = context.live.totp(codes)
        val model = VaultViewItem.Totp(
            id = display.id("login.totp"),
            elevation = 1.dp,
            title = translate(Res.string.one_time_password),
            shortcut = display.shortcut(
                KeyShortcut(
                    GlobalShortcutKey.C,
                    isCtrlPressed = true,
                    isAltPressed = true,
                ),
            ),
            copy = context.copy,
            totp = cipherLoginTotp.token,
            localStateFlow = localStateFlow,
        )
        emit(model)
    } else if (login.totpUnsupported != null) {
        // Show the value Keyguard can not generate codes
        // from, so the user knows it is there.
        if (!cipher.ignores(DWatchtowerAlertType.TWO_FA_UNUSABLE)) {
            val info = VaultViewItem.Info(
                id = display.id("info.totp.unsupported"),
                name = translate(Res.string.item_totp_unsupported_title),
                message = translate(Res.string.item_totp_unsupported_text),
            )
            emit(info)
        }
        val model = create(
            copy = context.copy,
            cryptoGenerator = services.cryptoGenerator,
            cipherLocalId = cipher.id,
            id = display.id("login.totp"),
            accountId = context.account.id,
            title = translate(Res.string.one_time_password),
            value = login.totpUnsupported,
            verify = secrecy.secretVerify(),
            visibility = secrecy.secretVisibility(),
            monospace = true,
            elevated = true,
            badge = VaultViewItem.Value.Badge(
                text = translate(Res.string.item_totp_unsupported_badge),
                score = 0.5f,
            ),
            leading = {
                IconBox(main = Icons.Outlined.KeyguardTwoFa)
            },
        )
        emit(model)
    }
}

private fun RememberStateFlowScope.loginPasskeyItems(
    context: CipherContentContext,
    cipher: DSecret,
    login: DSecret.Login,
) = flow<VaultViewItem> {
    val display = context.display
    val vault = context.vault
    val fido2Credentials = login.fido2Credentials
    if (fido2Credentials.isEmpty()) {
        return@flow
    }
    val loginPasskeysItem = VaultViewItem.Section(
        id = display.id("login.passkey.header"),
        text = translate(Res.string.passkeys),
    )
    emit(loginPasskeysItem)
    val keys = fido2Credentials.detailElementKeys { it.elementId }
    fido2Credentials.forEachIndexed { index, item ->
        val onUse = when (val mode = vault?.mode) {
            is AppMode.PickPasskey -> passkeyPickAction(
                mode = mode,
                cipher = cipher,
                credential = item,
                passkeyTargetCheck = vault.passkeyTargetCheck,
                authorize = vault.authorize,
            )

            else -> null
        }
        val model = VaultViewItem.Passkey(
            id = display.id("login.passkey." + keys[index]),
            value = item.userDisplayName
                .takeIf { !it.isNullOrEmpty() },
            source = item,
            onUse = onUse,
            onClick = vault?.let { vault ->
                // lambda
                {
                    val route = vault.passkeysCredentialViewRouteFactory.create(
                        args = PasskeysCredentialViewRoute.Args(
                            cipherId = cipher.id,
                            credentialId = item.credentialId,
                            model = item,
                        ),
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                }
            },
        )
        emit(model)
    }
}
