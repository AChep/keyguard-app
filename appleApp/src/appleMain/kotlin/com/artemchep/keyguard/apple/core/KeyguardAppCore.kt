package com.artemchep.keyguard.apple.core

import com.artemchep.keyguard.apple.KeyguardCore
import com.artemchep.keyguard.apple.auth.MessageSnapshot
import com.artemchep.keyguard.util.io.toNSData
import platform.Foundation.NSData

/**
 * The app lifecycle: scene phase, vault status, lock and sync, the app-wide message bus, onboarding
 * and icons. Reached through [KeyguardCore.app].
 */
@Suppress("TooManyFunctions") // One Swift-facing forwarder per bridge action.
class KeyguardAppCore internal constructor(
    private val controllers: CoreControllers,
) {
    private val appLifecycleController get() = controllers.appLifecycleController
    private val iconImageBridge get() = controllers.iconImageBridge
    private val onboardingController get() = controllers.onboardingController
    private val messagesController get() = controllers.messagesController

    /** Report every SwiftUI `scenePhase` change; the sync worker and the auto-lock timer follow it. */
    fun setScenePhase(phase: KeyguardScenePhase) = appLifecycleController.setScenePhase(phase)

    /** Main app only; a no-op in the AutoFill runtime and on repeat calls. */
    fun startAutomaticBackups() = appLifecycleController.startAutomaticBackups()

    /** Main app only; a no-op in the AutoFill runtime and on repeat calls. */
    fun startWatchtower() = appLifecycleController.startWatchtower()

    /** [onChange] runs on the main thread on every status change. */
    fun observeStatus(
        onChange: (KeyguardVaultStatus) -> Unit,
    ): KeyguardCancellable = appLifecycleController.observeStatus(onChange)

    fun lockVault() = appLifecycleController.lockVault()

    /** Closes this extension core permanently. Await before completing or cancelling AutoFill. */
    @Throws(Exception::class)
    suspend fun closeAutofillSession() = appLifecycleController.closeAutofillSession()

    fun syncVault() = appLifecycleController.syncVault()

    /**
     * Downloads the image of an `iconKey` from a snapshot. Returns `nil` if the icon
     * settings do not allow it or there is nothing to load; throws if the download fails.
     */
    @Throws(Exception::class)
    suspend fun loadIcon(key: String): NSData? = iconImageBridge.load(key)?.toNSData()

    // First-run onboarding

    /** Emits `true` once [markOnboarded] has run, `false` before: the inverse of the Compose banner's visibility. */
    fun observeOnboarding(
        onChange: (Boolean) -> Unit,
    ): KeyguardCancellable = onboardingController.observeOnboarding(onChange)

    fun markOnboarded() = onboardingController.markOnboarded()

    /** [onMessage] runs on the main thread. */
    fun observeMessages(
        onMessage: (MessageSnapshot) -> Unit,
    ): KeyguardCancellable = messagesController.observeMessages(onMessage)
}
