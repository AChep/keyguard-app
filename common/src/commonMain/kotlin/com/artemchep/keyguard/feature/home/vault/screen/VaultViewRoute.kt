package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.RouteDescriptor

data class VaultViewRoute(
    val itemId: String,
    val accountId: String,
    val tag: String? = null,
    /**
     * Focus the first field of the item in keyboard input mode. Not in
     * the [descriptor], so a restored item view does not take focus.
     */
    val focusFirstField: Boolean = false,
    /** A waiting item must still belong to this collection when the route opens. */
    val expectedCollectionId: String? = null,
) : Route {
    override val descriptor get() = if (expectedCollectionId == null) {
        RouteDescriptor.VaultCipherView(itemId, accountId)
    } else {
        // A restored identifier without its collection could refer to a different item.
        super.descriptor
    }

    @Composable
    override fun Content() {
        VaultViewScreen(
            itemId = itemId,
            accountId = accountId,
            focusFirstField = focusFirstField,
            expectedCollectionId = expectedCollectionId,
        )
    }
}
