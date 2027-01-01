package com.artemchep.keyguard.feature.home.vault.screen

import arrow.core.Either
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.EquivalentDomainsBuilderFactory
import com.artemchep.keyguard.common.model.firstOrNull
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.usecase.CheckPasswordLeak
import com.artemchep.keyguard.common.usecase.CipherExpiringCheck
import com.artemchep.keyguard.common.usecase.CipherIncompleteCheck
import com.artemchep.keyguard.common.usecase.GetCheckPinPasswords
import com.artemchep.keyguard.common.usecase.GetPasskeys
import com.artemchep.keyguard.common.usecase.GetTwoFa
import com.artemchep.keyguard.common.usecase.GetWatchtowerUnreadAlerts
import com.artemchep.keyguard.common.usecase.MarkWatchtowerAlertAsRead
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactivePasskey
import com.artemchep.keyguard.common.usecase.impl.WatchtowerInactiveTfa
import com.artemchep.keyguard.feature.crashlytics.crashlyticsTap
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.passkeys.directory.PasskeysServiceViewDialogRoute
import com.artemchep.keyguard.feature.tfa.directory.TwoFaServiceViewDialogRoute
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import org.koin.core.scope.Scope

internal fun Scope.vaultDetailWatchtower() = VaultDetailWatchtower(
    getPasskeys = get(),
    getTwoFa = get(),
    tldService = get(),
    equivalentDomainsBuilderFactory = get(),
    getWatchtowerUnreadAlerts = get(),
    markWatchtowerAlertAsRead = get(),
    checkPasswordLeak = get(),
    getCheckPinPasswords = get(),
    cipherExpiringCheck = get(),
    cipherIncompleteCheck = get(),
)

internal class VaultDetailWatchtower(
    private val getPasskeys: GetPasskeys,
    private val getTwoFa: GetTwoFa,
    private val tldService: TldService,
    equivalentDomainsBuilderFactory: EquivalentDomainsBuilderFactory,
    private val getWatchtowerUnreadAlerts: GetWatchtowerUnreadAlerts,
    private val markWatchtowerAlertAsRead: MarkWatchtowerAlertAsRead,
    val checkPasswordLeak: CheckPasswordLeak,
    val getCheckPinPasswords: GetCheckPinPasswords,
    val cipherExpiringCheck: CipherExpiringCheck,
    val cipherIncompleteCheck: CipherIncompleteCheck,
) {
    private val equivalentDomainsBuilder = equivalentDomainsBuilderFactory.build()

    fun markReadWhenVisible(
        screen: RememberStateFlowScope,
        itemId: String,
    ) = with(screen) {
        val cipherId = CipherId(itemId)
        launchUi {
            getWatchtowerUnreadAlerts()
                .map { it.firstOrNull(cipherId) != null }
                .onEach { unread ->
                    if (unread) markWatchtowerAlertAsRead(cipherId).launchIn(appScope)
                }
                .launchIn(this)
        }
    }

    /** Watchtower libraries are optional and can load after the first usable fields. */
    fun alerts(access: VaultDetailAccess) = flow {
        emit(emptyList<VaultViewItem>())
        val rows = Either.catch {
            access.binding.loginWatchtowerItems(access.cipher)
        }.getOrNull().orEmpty()
        if (rows.isNotEmpty()) emit(rows)
    }

    private suspend fun RememberStateFlowScope.loginWatchtowerItems(cipher: DSecret): List<VaultViewItem> {
        if (cipher.login == null) return emptyList()
        return buildList {
            if (WatchtowerInactiveTfa.canHaveAlert(cipher)) {
                inactiveTotpItem(cipher)?.let { add(it) }
            }
            if (WatchtowerInactivePasskey.canHaveAlert(cipher)) {
                inactivePasskeyItem(cipher)?.let { add(it) }
            }
        }
    }

    private suspend fun RememberStateFlowScope.inactiveTotpItem(cipher: DSecret): VaultViewItem.InactiveTotp? {
        val tfa = getTwoFa()
            .crashlyticsTap()
            .attempt()
            .bind()
            .getOrNull()
            .orEmpty()

        if (tfa.isEmpty()) return null
        return with(tldService) {
            val equivalentDomains = equivalentDomainsBuilder
                .getAndCache(cipher.accountId)
            WatchtowerInactiveTfa.match(
                cipher = cipher,
                tfaLibrary = tfa,
                equivalentDomains = equivalentDomains,
            ).firstOrNull()
        }?.let { service ->
            VaultViewItem.InactiveTotp(
                id = "error2",
                onClick = {
                    val route = TwoFaServiceViewDialogRoute(
                        args = TwoFaServiceViewDialogRoute.Args(service),
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
        }
    }

    private suspend fun RememberStateFlowScope.inactivePasskeyItem(cipher: DSecret): VaultViewItem.InactivePasskey? {
        val passkeyLibrary = getPasskeys()
            .crashlyticsTap()
            .attempt()
            .bind()
            .getOrNull()
            .orEmpty()

        if (passkeyLibrary.isEmpty()) return null
        return with(tldService) {
            val equivalentDomains = equivalentDomainsBuilder
                .getAndCache(cipher.accountId)
            WatchtowerInactivePasskey.match(
                cipher = cipher,
                passkeyLibrary = passkeyLibrary,
                equivalentDomains = equivalentDomains,
            ).firstOrNull()
        }?.let { service ->
            VaultViewItem.InactivePasskey(
                id = "error2.passkeys",
                info = service,
                onClick = {
                    val route = PasskeysServiceViewDialogRoute(
                        args = PasskeysServiceViewDialogRoute.Args(service),
                    )
                    val intent = NavigationIntent.NavigateToRoute(route)
                    navigate(intent)
                },
            )
        }
    }
}
