package com.artemchep.keyguard.provider.keyguard

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal actual fun canonicalRelayHost(host: String): String? = "https://$host/".toHttpUrlOrNull()?.host
