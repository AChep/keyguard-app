package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.auth.KeyguardPairingSession
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.keyguardsync.KeyguardDevicesSession

/**
 * Linking this app with the apps of other devices. Reached through [KeyguardCore.appLink].
 */
class KeyguardAppLinkCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val context get() = controllers.context
    private val navigationStackController get() = controllers.navigationStackController

    /**
     * Pairs this app with the app of another device; this device [scan]s the code of the
     * other one, or shows its own.
     */
    fun makeAppLinkPairingSession(scan: Boolean): KeyguardPairingSession =
        KeyguardPairingSession(context, scan).apply {
            navigationInterceptorProvider = { navigationStackController.interceptor(it) }
        }

    /** The devices of the link of this app. */
    fun makeAppLinkDevicesSession(): KeyguardDevicesSession =
        KeyguardDevicesSession(context, KeyguardDevicesSession.Target.AppLink).apply {
            navigationInterceptorProvider = { navigationStackController.interceptor(it) }
        }

    fun makeAppLinkDeviceDetailsSession(deviceId: String): AppLinkDeviceDetailsSession =
        AppLinkDeviceDetailsSession(context, deviceId)

    fun makeItemReceiveSession(): ItemReceiveSession = ItemReceiveSession(context)

    fun makeWebShareSession(itemId: String?): WebShareSession =
        WebShareSession(context, itemId, navigationStackController::interceptor)

    fun makeVaultAuthenticatorSession(result: VaultQrResult, fallback: String): VaultAuthenticatorSession =
        VaultAuthenticatorSession(context, result, fallback)

    fun makePhoneShareSession(): PhoneShareSession =
        PhoneShareSession(context, navigationStackController::interceptor)

    fun makeAppLinkSession(): AppLinkSession = AppLinkSession(context).apply {
        navigationInterceptorProvider = { navigationStackController.interceptor(it) }
    }

    /** How this device reaches its linked apps. */
    fun makeAppLinkConnectionSession(): AppLinkConnectionSession = AppLinkConnectionSession(context).apply {
        navigationInterceptorProvider = { navigationStackController.interceptor(it) }
    }
}
