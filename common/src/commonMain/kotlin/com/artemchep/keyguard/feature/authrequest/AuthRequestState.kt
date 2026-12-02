package com.artemchep.keyguard.feature.authrequest

import androidx.compose.runtime.Immutable
import com.artemchep.keyguard.common.model.Loadable
import kotlinx.collections.immutable.ImmutableList

/**
 * The state of the access request screens: the pending requests
 * of all the accounts and the details of one request.
 */
@Immutable
data class AuthRequestState(
    val items: Loadable<ImmutableList<AuthRequestItem>> = Loadable.Loading,
    /** Whether a reload asked by [onReload] is running. */
    val reloading: Boolean = false,
    /** Loads the requests from the server again. */
    val onReload: (() -> Unit)? = null,
)
