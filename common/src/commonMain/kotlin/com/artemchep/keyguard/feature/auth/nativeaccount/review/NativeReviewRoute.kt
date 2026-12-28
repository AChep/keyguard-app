package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.Route

/** Only local identifiers travel with the route. Values belong to the unlocked screen. */
internal sealed interface NativeReviewRoute : Route {
    val accountId: String

    data class Item(
        override val accountId: String,
        val cipherId: String,
        val canEdit: Boolean,
    ) : NativeReviewRoute

    data class Copy(
        override val accountId: String,
        val collection: Id,
    ) : NativeReviewRoute

    @Composable
    override fun Content() {
        NativeReviewScreen(this)
    }
}
