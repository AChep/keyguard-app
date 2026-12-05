package com.artemchep.keyguard.common.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The proxy that the app's HTTP traffic goes through while the vault
 * is unlocked. The [host], [port] and credentials apply only to the
 * [Mode.HTTP] and [Mode.SOCKS5] modes.
 */
@Serializable
data class NetworkProxyConfig(
    val mode: Mode = Mode.SYSTEM,
    val host: String = "",
    val port: Int = 0,
    val username: String = "",
    val password: Password = Password(""),
) {
    @Serializable
    enum class Mode {
        /** The platform's proxy settings, as without this setting. */
        @SerialName("system")
        SYSTEM,

        /** Direct connections, ignoring the platform's proxy settings. */
        @SerialName("none")
        NONE,

        /** An HTTP proxy that tunnels connections with `CONNECT`. */
        @SerialName("http")
        HTTP,

        /** A SOCKS5 proxy that also resolves the host names. */
        @SerialName("socks5")
        SOCKS5,
        ;

        /** `true` if the traffic goes through the proxy of the host and port. */
        val isManual: Boolean
            get() = this == HTTP || this == SOCKS5
    }

    /** `true` if the proxy expects a username and password. */
    val hasCredentials: Boolean
        get() = username.isNotEmpty()

    /** The address of the proxy, with an IPv6 address in brackets. */
    val hostAndPort: String
        get() {
            val host = if (':' in host) "[$host]" else host
            return "$host:$port"
        }
}
