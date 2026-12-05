package com.artemchep.keyguard.apple

import com.artemchep.keyguard.apple.account.KeyguardAccountsCore
import com.artemchep.keyguard.apple.add.KeyguardAddItemCore
import com.artemchep.keyguard.apple.agent.KeyguardAgentsCore
import com.artemchep.keyguard.apple.applink.KeyguardAppLinkCore
import com.artemchep.keyguard.apple.auth.KeyguardAuthCore
import com.artemchep.keyguard.apple.billing.KeyguardBillingCore
import com.artemchep.keyguard.apple.core.CoreControllers
import com.artemchep.keyguard.apple.core.KeyguardAppCore
import com.artemchep.keyguard.apple.core.KeyguardNavigationCore
import com.artemchep.keyguard.apple.core.KeyguardRuntime
import com.artemchep.keyguard.apple.core.KeyguardScenePhase
import com.artemchep.keyguard.apple.dialog.KeyguardDialogsCore
import com.artemchep.keyguard.apple.generator.KeyguardGeneratorCore
import com.artemchep.keyguard.apple.lists.KeyguardAutofillCore
import com.artemchep.keyguard.apple.send.KeyguardSendCore
import com.artemchep.keyguard.apple.settings.KeyguardSettingsCore
import com.artemchep.keyguard.apple.vault.KeyguardVaultCore
import com.artemchep.keyguard.apple.watchtower.KeyguardWatchtowerCore
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/**
 * How long the bridge may coalesce successive snapshot emissions of one
 * observer. Echo latency is invisible to the user: the SwiftUI edit
 * buffers display text locally and only reconcile against snapshots on
 * revision changes, so bursts (fast typing) can be batched aggressively.
 */
internal val SNAPSHOT_THROTTLE = 48.milliseconds

/**
 * Emits the first value immediately, then at most one value per [period],
 * always ending with the latest upstream value. Bounds the K/N -> Swift
 * bridging and SwiftUI diffing work to ~20 snapshots/s per observer while
 * typing, without ever dropping the final state.
 */
internal fun <T> Flow<T>.throttleLatest(
    period: Duration = SNAPSHOT_THROTTLE,
): Flow<T> = conflate()
    .transform { value ->
        emit(value)
        delay(period)
    }

/**
 * Exposes shared Keyguard logic to native SwiftUI clients, one domain per property:
 * `core.vault.makeVaultListSession(...)`, `core.settings.observeSecuritySettings(...)`.
 */
class KeyguardCore(runtime: KeyguardRuntime, initialScenePhase: KeyguardScenePhase) {
    constructor(runtime: KeyguardRuntime) : this(runtime, KeyguardScenePhase.ACTIVE)
    constructor() : this(KeyguardRuntime.APP)

    private val controllers = CoreControllers(runtime, initialScenePhase)

    val app = KeyguardAppCore(controllers)
    val auth = KeyguardAuthCore(controllers)
    val accounts = KeyguardAccountsCore(controllers)
    val appLink = KeyguardAppLinkCore(controllers)
    val vault = KeyguardVaultCore(controllers)
    val send = KeyguardSendCore(controllers)
    val addItem = KeyguardAddItemCore(controllers)
    val generator = KeyguardGeneratorCore(controllers)
    val watchtower = KeyguardWatchtowerCore(controllers)
    val autofill = KeyguardAutofillCore(controllers)
    val agents = KeyguardAgentsCore(controllers)
    val settings = KeyguardSettingsCore(controllers)
    val billing = KeyguardBillingCore(controllers)
    val navigation = KeyguardNavigationCore(controllers)
    val dialogs = KeyguardDialogsCore(controllers)
}
