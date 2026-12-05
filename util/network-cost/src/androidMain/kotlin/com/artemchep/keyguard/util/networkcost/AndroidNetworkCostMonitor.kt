package com.artemchep.keyguard.util.networkcost

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

/** Follows the default network through [ConnectivityManager]. */
class AndroidNetworkCostMonitor(
    context: Context,
) : NetworkCostMonitor {
    private val connectivityManager: ConnectivityManager? =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override val cost: Flow<NetworkCost> = callbackFlow {
        val manager = connectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                trySend(networkCapabilities.toNetworkCost())
            }

            override fun onLost(network: Network) {
                trySend(NetworkCost.UNKNOWN)
            }
        }
        send(manager?.currentNetworkCost() ?: NetworkCost.UNKNOWN)
        // Registration fails without the permission, or past the app's limit of callbacks.
        val registered = manager != null &&
            runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
        if (!registered) {
            send(NetworkCost.UNKNOWN)
        }
        awaitClose {
            if (registered) {
                manager.unregisterNetworkCallback(callback)
            }
        }
    }
        // Only the latest cost matters.
        .conflate()
        .distinctUntilChanged()
}

private fun ConnectivityManager.currentNetworkCost(): NetworkCost = runCatching {
    activeNetwork
        ?.let(::getNetworkCapabilities)
        ?.toNetworkCost()
}.getOrNull() ?: NetworkCost.UNKNOWN

private fun NetworkCapabilities.toNetworkCost(): NetworkCost =
    networkCost(Build.VERSION.SDK_INT, ::hasCapability)

/**
 * A network is metered unless it says otherwise. From Android 11 a plan can also lift
 * the cap for a while.
 */
// The SDK check is on [sdkInt].
@SuppressLint("InlinedApi")
internal fun networkCost(
    sdkInt: Int,
    hasCapability: (Int) -> Boolean,
): NetworkCost {
    val notMetered = hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
        sdkInt >= Build.VERSION_CODES.R &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED)
    return if (notMetered) NetworkCost.UNMETERED else NetworkCost.METERED
}
