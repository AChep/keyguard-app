package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route

/**
 * The collection [collectionId] of the shareable native account [accountId], by its local id: how
 * many items it holds, and who can read it. The route has no descriptor, as
 * [com.artemchep.keyguard.feature.auth.nativeaccount.devices.NativeAccountDevicesRoute].
 */
data class NativeCollectionRoute(
    val accountId: String,
    val collectionId: String,
) : Route {
    @Composable
    override fun Content() {
        NativeCollectionScreen(
            accountId = accountId,
            collectionId = collectionId,
        )
    }
}
