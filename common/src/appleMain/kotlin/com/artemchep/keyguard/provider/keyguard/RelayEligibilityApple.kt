package com.artemchep.keyguard.provider.keyguard

import platform.Foundation.NSURL

internal actual fun canonicalRelayHost(host: String): String? = NSURL.URLWithString("https://$host/")?.host
