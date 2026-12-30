package com.artemchep.keyguard.apple.applink

import com.artemchep.keyguard.apple.core.CoreContext
import com.artemchep.keyguard.apple.core.DetailSession
import com.artemchep.keyguard.apple.core.KeyguardCancellable
import com.artemchep.keyguard.apple.core.collectOnMain
import com.artemchep.keyguard.apple.core.newHeadlessStateFlowScope
import com.artemchep.keyguard.apple.core.sessionKoin
import com.artemchep.keyguard.apple.keyguardsync.KeyguardDevicesSnapshot
import com.artemchep.keyguard.apple.keyguardsync.toStatus
import com.artemchep.keyguard.feature.applink.AppLinkDeviceDetailsState
import com.artemchep.keyguard.feature.applink.appLinkDeviceDetailsStateProducer

data class AppLinkDeviceDetailsSnapshot(
    val loaded: Boolean,
    val failed: Boolean,
    val device: Device?,
) {
    data class Device(
        val id: String,
        val name: String,
        val platform: String,
        val platformLabel: String,
        val health: KeyguardDevicesSnapshot.Status,
        val status: String,
        val linkedTitle: String,
        val linkedAt: String,
        val lastContact: String?,
        val fingerprint: String,
    )
}

class AppLinkDeviceDetailsSession internal constructor(
    private val ctx: CoreContext,
    private val deviceId: String,
) {
    private val session = DetailSession<AppLinkDeviceDetailsSnapshot, AppLinkDeviceDetailsState>()

    fun observe(onChange: (AppLinkDeviceDetailsSnapshot) -> Unit): KeyguardCancellable =
        session.observe(onChange) { publish ->
            fun update(state: AppLinkDeviceDetailsState) = publish(state.toSnapshot(), state)
            ctx.launchSessionObserver(onLocked = { update(AppLinkDeviceDetailsState.Loading) }) { state ->
                val scope = state.sessionKoin
                ctx.koin.newHeadlessStateFlowScope("app_link_device_details", this)
                    .appLinkDeviceDetailsStateProducer(deviceId, scope.get(), scope.get(), scope.get())
                    .collectOnMain { update(it) }
            }
        }

    fun retry() = session.withActions { (it as? AppLinkDeviceDetailsState.Failed)?.retry?.invoke() }

    fun copyId() = session.withActions { (it as? AppLinkDeviceDetailsState.Content)?.copyId?.invoke() }

    fun copyFingerprint() =
        session.withActions { (it as? AppLinkDeviceDetailsState.Content)?.copyFingerprint?.invoke() }
}

private fun AppLinkDeviceDetailsState.toSnapshot() = AppLinkDeviceDetailsSnapshot(
    loaded = this !is AppLinkDeviceDetailsState.Loading,
    failed = this is AppLinkDeviceDetailsState.Failed,
    device = (this as? AppLinkDeviceDetailsState.Content)?.let {
        AppLinkDeviceDetailsSnapshot.Device(
            id = it.deviceId,
            name = it.name,
            platform = it.platform,
            platformLabel = it.platformLabel,
            health = it.health.toStatus(),
            status = it.status,
            linkedTitle = it.linkedTitle,
            linkedAt = it.linkedAt,
            lastContact = it.lastContact,
            fingerprint = it.fingerprint,
        )
    },
)
