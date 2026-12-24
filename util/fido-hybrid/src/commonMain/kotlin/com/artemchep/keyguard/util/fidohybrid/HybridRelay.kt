@file:Suppress("MagicNumber") // CTAP hybrid tunnel domain encoding.

package com.artemchep.keyguard.util.fidohybrid

import com.artemchep.keyguard.nativecrypto.NativeCrypto

/** The advertised domain ID is the sole source of the WebSocket destination. */
data class HybridRelay(val domainId: Int) {
    companion object {
        val GOOGLE = HybridRelay(0)
        val APPLE = HybridRelay(1)
    }

    val host: String = when (domainId) {
        0 -> "cable.ua5v.com"
        1 -> "cable.auth.com"
        in ASSIGNED_DOMAIN_COUNT..65535 -> deriveTunnelDomain(domainId)
        else -> throw IllegalArgumentException("Invalid hybrid relay domain ID")
    }

    fun newTunnelUrl(id: String): String {
        require(id.length == TUNNEL_ID_LENGTH && id.all { it in '0'..'9' || it in 'a'..'f' })
        return "wss://$host/cable/new/$id"
    }
}

internal const val ASSIGNED_DOMAIN_COUNT = 256
private const val TUNNEL_ID_LENGTH = 32
private const val DOMAIN_ALPHABET = "abcdefghijklmnopqrstuvwxyz234567"
private val domainSuffixes = listOf(".com", ".org", ".net", ".info")

/** CTAP §11.5.1: the domain ID and the first eight digest bytes are both little-endian. */
private fun deriveTunnelDomain(domainId: Int): String {
    val input = "caBLEv2 tunnel server domain".encodeToByteArray() +
        byteArrayOf(domainId.toByte(), (domainId ushr 8).toByte(), 0)
    val digest = NativeCrypto.primitives.sha256(input)
    var value = 0L
    for (index in 7 downTo 0) {
        value = (value shl 8) or (digest[index].toLong() and 0xff)
    }
    val suffix = domainSuffixes[(value and 3).toInt()]
    value = value ushr 2
    return buildString {
        append("cable.")
        while (value != 0L) {
            append(DOMAIN_ALPHABET[(value and 31).toInt()])
            value = value ushr 5
        }
        append(suffix)
    }
}

fun interface HybridTunnelConnector {
    suspend fun connect(
        relay: HybridRelay,
        id: String,
        block: suspend (HybridTunnel) -> Unit,
    )
}
