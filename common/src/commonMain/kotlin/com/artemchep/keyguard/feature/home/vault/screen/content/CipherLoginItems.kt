package com.artemchep.keyguard.feature.home.vault.screen.content

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Password
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import arrow.core.Either
import arrow.core.getOrElse
import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.CheckPasswordLeakRequest
import com.artemchep.keyguard.common.model.DFilter
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.common.model.alertScore
import com.artemchep.keyguard.common.model.formatH
import com.artemchep.keyguard.common.model.ignores
import com.artemchep.keyguard.common.model.isSkippedPinCode
import com.artemchep.keyguard.common.model.isWatchtowerEligible
import com.artemchep.keyguard.common.service.placeholder.create
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactivePasskey
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactiveTfa
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.barcodetype.BarcodeTypeRoute
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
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
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServiceViewDialogRoute
import com.artemchep.keyguard.feature.passkeys.passkeyPickAction
import com.artemchep.keyguard.feature.passwordmemory.PasswordMemoryRoute
import com.artemchep.keyguard.feature.send.action.createShareAction
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServiceViewDialogRoute
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.UsernameVariationIcon
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.icons.iconSmall
import com.artemchep.keyguard.ui.totp.formatCode2
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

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
    val vault = context.vault
    if (vault != null) {
        emitAll(loginWatchtowerItems(context, vault, cipher, login))
    }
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
    val usernameVariation = if (hasWiFi) {
        UsernameVariation2.Ssid
    } else {
        UsernameVariation2.of(
            services.getGravatarUrl,
            cipherLoginUsername,
        )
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
        elevated = true,
        leading = {
            UsernameVariationIcon(usernameVariation = usernameVariation)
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
    val skipPinChecks = cipherLoginPassword.isSkippedPinCode(
        checkPinPasswords = vault?.checkPinPasswords ?: true,
    )
    val scoreRaw = if (skipPinChecks) {
        null
    } else {
        services.getPasswordStrength(cipherLoginPassword).attempt().bind().getOrNull()?.score
    }

    val pwnage = vault?.checkPasswordLeak
        ?.takeUnless { skipPinChecks }
        ?.invoke(CheckPasswordLeakRequest(cipherLoginPassword))
        ?.attempt()
        ?.asFlow()
        ?.map {
            val occurrences = it.getOrElse { 0 }
            if (
                occurrences > 0 &&
                !cipher.ignores(DWatchtowerAlertType.PWNED_PASSWORD)
            )
                VaultViewItem.Value.Badge(
                    text = translate(Res.string.password_pwned_label),
                    score = 0f,
                )
            else null
        }
        ?.stateIn(context.sharingScope, SharingStarted.Eagerly, null)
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
        badge = scoreRaw
            ?.takeUnless { secrecy.hasCanNotSeePassword }
            ?.let {
                val text = translate(it.formatH())
                val score = it.alertScore()
                VaultViewItem.Value.Badge(
                    text = text,
                    score = score,
                )
            },
        badge2 = listOfNotNull(pwnage),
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

    // A copy of an item is not in the vault: the count of
    // the reused passwords is of the vault only.
    val reusedPasswords = if (
        vault != null &&
        cipher.isWatchtowerEligible &&
        !cipher.ignores(DWatchtowerAlertType.REUSED_PASSWORD)
    ) {
        context.ciphers
            .count {
                it.login?.password == cipherLoginPassword
            }
    } else {
        0
    }
    if (reusedPasswords > 1) {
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
        // vault_view_password_revision_label
        val b = VaultViewItem.Label(
            id = display.id("login.password.revision"),
            text = AnnotatedString(
                translate(
                    Res.string.vault_view_password_revision_label,
                    services.dateFormatter.formatDateTime(passwordDate),
                ),
            ),
        )
        emit(b)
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
    val cipherLoginTotp = login.totp
    if (cipherLoginTotp != null) {
        val sharing = SharingStarted.WhileSubscribed(1000L)
        val localStateFlow = services.getTotpCode(cipherLoginTotp.token)
            .map { result ->
                when (result) {
                    is Either.Left -> result
                    is Either.Right -> {
                        val code = result.value
                        // Format the totp code, so it's easier to
                        // read for the user.
                        val codes = code.formatCode2()
                        val dropdown = buildContextItems {
                            section {
                                this += context.copy.FlatItemAction(
                                    id = display.id("cipher.totp.copyCode"),
                                    title = Res.string.copy_otp_code.wrap(),
                                    value = code.code,
                                )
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
                                )
                                this += createShareAction(
                                    translator = this@loginTotpItems,
                                    text = code.code,
                                    navigate = ::navigate,
                                )
                            }
                        }

                        Either.Right(
                            VaultViewItem.Totp.LocalState(
                                codes = codes,
                                dropdown = dropdown,
                            ),
                        )
                    }
                }
            }
            .map { result ->
                result
                    .getOrElse {
                        VaultViewItem.Totp.LocalState(
                            codes = persistentListOf(),
                            dropdown = persistentListOf(),
                        )
                    }
            }
            .persistingStateIn(context.sharingScope, sharing)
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

/** The Watchtower alerts of a login: a website that supports 2FA or passkeys. */
private fun RememberStateFlowScope.loginWatchtowerItems(
    context: CipherContentContext,
    vault: CipherContentVaultContext,
    cipher: DSecret,
    login: DSecret.Login,
) = flow<VaultViewItem> {
    val display = context.display
    val tfaAlert = login.totp == null &&
        login.totpUnsupported == null &&
        // A login that has a passkey instead of a password
        // does not need a second factor.
        !(login.fido2Credentials.isNotEmpty() && login.password.isNullOrEmpty()) &&
        !cipher.ignores(DWatchtowerAlertType.TWO_FA_WEBSITE)
    if (tfaAlert) {
        val tfa = vault.getTwoFa()
            .crashlyticsTap()
            .attempt()
            .bind()
            .getOrNull()
            .orEmpty()

        val isUnsecure = with(vault.tldService) {
            val equivalentDomains = vault.equivalentDomainsBuilder
                .getAndCache(cipher.accountId)
            WatchtowerInactiveTfa.match(
                cipher = cipher,
                tfaLibrary = tfa,
                equivalentDomains = equivalentDomains,
            ).firstOrNull()
        }
        if (isUnsecure != null) {
            val model = VaultViewItem.InactiveTotp(
                id = display.id("error2"),
                chevron = false,
                onClick = {
                    val route = TwoFaServiceViewDialogRoute(
                        args = TwoFaServiceViewDialogRoute.Args(isUnsecure),
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
            emit(model)
        }
    }
    if (
        login.fido2Credentials.isEmpty() &&
        !cipher.ignores(DWatchtowerAlertType.PASSKEY_WEBSITE)
    ) {
        val passkeyLibrary = vault.getPasskeys()
            .crashlyticsTap()
            .attempt()
            .bind()
            .getOrNull()
            .orEmpty()

        val isUnsecure = with(vault.tldService) {
            val equivalentDomains = vault.equivalentDomainsBuilder
                .getAndCache(cipher.accountId)
            WatchtowerInactivePasskey.match(
                cipher = cipher,
                passkeyLibrary = passkeyLibrary,
                equivalentDomains = equivalentDomains,
            ).firstOrNull()
        }
        if (isUnsecure != null) {
            val model = VaultViewItem.InactivePasskey(
                id = display.id("error2.passkeys"),
                info = isUnsecure,
                onClick = {
                    val route = PasskeysServiceViewDialogRoute(
                        args = PasskeysServiceViewDialogRoute.Args(isUnsecure),
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
            emit(model)
        }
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
    fido2Credentials.forEachIndexed { index, item ->
        val onUse = when (val mode = vault?.mode) {
            is AppMode.PickPasskey -> passkeyPickAction(
                mode = mode,
                cipher = cipher,
                credential = item,
                passkeyTargetCheck = vault.passkeyTargetCheck,
                granted = vault.elevatedAccessGranted,
            )

            else -> null
        }
        val model = VaultViewItem.Passkey(
            id = display.id("login.passkey.index$index"),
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
