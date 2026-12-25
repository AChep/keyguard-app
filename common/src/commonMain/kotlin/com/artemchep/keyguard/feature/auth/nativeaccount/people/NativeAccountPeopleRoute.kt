package com.artemchep.keyguard.feature.auth.nativeaccount.people

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

/**
 * The people of the native account [accountId], by its local id, for its host: each person, what
 * they may read and their devices; inviting a person, giving access, removing a person, and cutting
 * off a device. The route has no descriptor, as
 * [com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute].
 */
data class NativeAccountPeopleRoute(val accountId: String) : Route {
    @Composable
    override fun Content() {
        NativeAccountPeopleScreen(
            accountId = accountId,
        )
    }
}
