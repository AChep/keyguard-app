package com.artemchep.keyguard.apple.watchtower

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardCancellable

/**
 * Watchtower and its settings. Reached through [KeyguardCore.watchtower].
 */
class KeyguardWatchtowerCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val watchtowerController get() = controllers.watchtowerController

    fun makeWatchtowerSession(): WatchtowerSession = watchtowerController.makeSession()

    // Watchtower settings

    fun observeWatchtowerSettings(
        onChange: (WatchtowerSettingsSnapshot) -> Unit,
    ): KeyguardCancellable = watchtowerController.observeWatchtowerSettings(onChange)

    fun setCheckPwnedPasswords(value: Boolean) = watchtowerController.setCheckPwnedPasswords(value)

    fun setCheckPwnedServices(value: Boolean) = watchtowerController.setCheckPwnedServices(value)

    fun setCheckTwoFa(value: Boolean) = watchtowerController.setCheckTwoFa(value)

    fun setCheckPasskeys(value: Boolean) = watchtowerController.setCheckPasskeys(value)

    fun setCheckPinPasswords(value: Boolean) = watchtowerController.setCheckPinPasswords(value)

    /** A blank [token] clears the saved one; input that fails [isValidHibpApiToken] is ignored. */
    fun setHibpApiToken(token: String) = watchtowerController.setHibpApiToken(token)

    /** True for a blank [token] (clears it) or a well-formed HIBP API token, ignoring surrounding whitespace. */
    fun isValidHibpApiToken(token: String): Boolean = watchtowerController.isValidHibpApiToken(token)
}
