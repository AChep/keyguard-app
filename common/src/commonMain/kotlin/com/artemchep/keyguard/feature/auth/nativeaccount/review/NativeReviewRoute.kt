package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.createElevatedAccessVerify
import com.artemchep.keyguard.feature.confirmation.elevatedaccess.runVerified
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewTarget

/** Only local identifiers travel with the route. Values belong to the unlocked screen. */
internal sealed interface NativeReviewRoute : Route {
    val accountId: String

    data class Item(
        override val accountId: String,
        val target: NativeReviewTarget,
        private val sessionId: String,
    ) : NativeReviewRoute {
        // A navigation stack can survive a vault lock. Its verification cannot.
        fun belongsTo(currentSessionId: String?): Boolean = currentSessionId == sessionId

        override fun toString(): String = "NativeReviewRoute.Item([redacted])"
    }

    data class Copy(
        override val accountId: String,
        val collection: Id,
    ) : NativeReviewRoute

    @Composable
    override fun Content() {
        NativeReviewScreen(this)
    }
}

/** Both entry points use the item's verification gate. A list never shares a grant between rows. */
internal fun RememberStateFlowScope.nativeReviewAction(
    accountId: String,
    target: NativeReviewTarget,
    sessionId: String,
    verify: ((() -> Unit) -> Unit)? = createElevatedAccessVerify(required = target.reprompt),
    open: (NativeReviewRoute.Item) -> Unit,
): () -> Unit = {
    verify.runVerified { open(NativeReviewRoute.Item(accountId, target, sessionId)) }
}
