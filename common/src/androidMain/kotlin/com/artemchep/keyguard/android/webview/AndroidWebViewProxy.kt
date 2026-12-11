package com.artemchep.keyguard.android.webview

import android.webkit.HttpAuthHandler
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.http.proxy.NetworkProxyState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * Applies the network proxy to the app's web views. The override is
 * process-wide, so apply it before each web view loads a page.
 */
class AndroidWebViewProxy(
    private val state: NetworkProxyState,
) {
    sealed interface Result {
        /** The web views use the [proxy]; `null` for the platform's proxy settings. */
        data class Ready(
            val proxy: NetworkProxyConfig?,
        ) : Result

        /**
         * The web views can not use the proxy: no WebView is installed, the
         * WebView is too old, the proxy is a SOCKS5 proxy with credentials,
         * which WebView does not send, or WebView rejects the address of the
         * proxy.
         */
        data object Unsupported : Result
    }

    private val mutex = Mutex()

    /**
     * `true` if this process may have overridden the proxy of the web views.
     * Set before the override and reset after the clear completes, so a
     * cancelled call never leaves an override behind unnoticed.
     */
    private var overridden = false

    suspend fun apply(): Result = mutex.withLock {
        val proxy = state.current()
        if (proxy == null) {
            // Without an override there is nothing to clear, and touching the
            // controller would start the WebView engine.
            if (overridden) {
                awaitController { clearProxyOverride(Runnable::run, it) }
                overridden = false
            }
            return@withLock Result.Ready(proxy = null)
        }

        val isSupported = !(proxy.mode == NetworkProxyConfig.Mode.SOCKS5 && proxy.hasCredentials) &&
            // Without a WebView package the feature check throws.
            WebView.getCurrentWebViewPackage() != null &&
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)
        if (!isSupported) {
            return@withLock Result.Unsupported
        }
        try {
            val config = proxy.toProxyConfig()
            overridden = true
            awaitController { setProxyOverride(config, Runnable::run, it) }
        } catch (_: IllegalArgumentException) {
            // WebView rejects a proxy rule it can not parse; the page must not
            // load without the proxy.
            return@withLock Result.Unsupported
        }
        Result.Ready(proxy = proxy)
    }

    /** Calls the [ProxyController], and waits until the change applies. */
    private suspend fun awaitController(
        block: ProxyController.(onApplied: Runnable) -> Unit,
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            ProxyController.getInstance().block(Runnable { continuation.resume(Unit) })
        }
    }
}

private fun NetworkProxyConfig.toProxyConfig(): ProxyConfig {
    val builder = ProxyConfig.Builder()
    when (mode) {
        NetworkProxyConfig.Mode.HTTP -> builder
            .addProxyRule("http://$hostAndPort")
            // By default WebView sends localhost and link-local addresses
            // directly. Needs only PROXY_OVERRIDE: it adds the `<-loopback>`
            // bypass rule, and has no feature check of its own.
            .removeImplicitRules()
        // WebView reads `socks://` as SOCKS4, which resolves the
        // host names on the device.
        NetworkProxyConfig.Mode.SOCKS5 -> builder
            .addProxyRule("socks5://$hostAndPort")
            .removeImplicitRules()
        NetworkProxyConfig.Mode.NONE,
        NetworkProxyConfig.Mode.SYSTEM,
        -> builder.addDirect()
    }
    return builder.build()
}

/**
 * Sends the credentials of the HTTP [proxy] when it asks for them, once.
 * A website's request for credentials does not get them.
 */
open class NetworkProxyWebViewClient(
    private val proxy: NetworkProxyConfig?,
) : WebViewClient() {
    private var answered = false

    override fun onReceivedHttpAuthRequest(
        view: WebView?,
        handler: HttpAuthHandler,
        host: String?,
        realm: String?,
    ) {
        val proxy = proxy
            ?.takeIf { it.mode == NetworkProxyConfig.Mode.HTTP && it.hasCredentials }
            ?.takeIf { host == it.host || host == "${it.host}:${it.port}" }
        if (proxy == null || answered) {
            super.onReceivedHttpAuthRequest(view, handler, host, realm)
            return
        }
        answered = true
        handler.proceed(proxy.username, proxy.password.value)
    }
}
