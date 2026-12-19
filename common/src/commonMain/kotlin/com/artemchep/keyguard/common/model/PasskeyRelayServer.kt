package com.artemchep.keyguard.common.model

sealed class PasskeyRelayServer(
    val key: String,
) {
    data object Google : PasskeyRelayServer("google")

    data object Apple : PasskeyRelayServer("apple")

    data class Custom(val domainId: Int) : PasskeyRelayServer("$CUSTOM_PREFIX$domainId") {
        init {
            require(domainId in FIRST_CUSTOM_ID..LAST_CUSTOM_ID)
        }
    }

    companion object {
        private const val CUSTOM_PREFIX = "custom:"
        private const val FIRST_CUSTOM_ID = 256
        private const val LAST_CUSTOM_ID = 65535
        private const val KEYGUARD_DOMAIN_ID = 273

        // Keep the same stored choice for users who entered the ID manually.
        val KEYGUARD = Custom(KEYGUARD_DOMAIN_ID)

        fun fromKey(key: String): PasskeyRelayServer? = when {
            key == Google.key -> Google
            key == Apple.key -> Apple
            key.startsWith(CUSTOM_PREFIX) -> parseCustom(key.removePrefix(CUSTOM_PREFIX))
            else -> null
        }

        fun parseCustom(input: String): Custom? {
            if (!input.all { it in '0'..'9' }) return null
            return input.toIntOrNull()
                ?.takeIf { it in FIRST_CUSTOM_ID..LAST_CUSTOM_ID }
                ?.let(::Custom)
        }
    }
}
