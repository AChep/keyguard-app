package com.artemchep.keyguard.common.service.deeplink

import kotlinx.coroutines.flow.Flow

interface DeeplinkService {
    companion object {
        const val CUSTOM_FILTER = "customFilter"
        const val CUSTOM_HOME = "customHome"

        /** A `keyguard://` link of a screen to open, see `RouteDescriptorDeepLink`. */
        const val ROUTE = "route"
    }

    fun get(key: String): String?

    fun getFlow(key: String): Flow<String?>

    fun put(key: String, value: String?)

    fun clear(key: String)
}
