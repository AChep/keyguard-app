package com.artemchep.keyguard.test.transport

import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import com.artemchep.keyguard.Main
import com.artemchep.keyguard.android.webview.AndroidWebViewProxy
import com.artemchep.keyguard.android.webview.NetworkProxyWebViewClient
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.common.service.http.proxy.KeyguardNetworkProxyJvm
import com.artemchep.keyguard.common.service.http.proxy.PROXY_ONLY_HOST
import com.artemchep.keyguard.common.service.http.proxy.TestHttpProxy
import com.artemchep.keyguard.common.service.http.proxy.TestHttpTarget
import com.artemchep.keyguard.common.service.http.proxy.TestNetworkProxySetting
import com.artemchep.keyguard.common.service.http.proxy.TestSocksProxy
import com.artemchep.keyguard.common.service.http.proxy.http
import com.artemchep.keyguard.common.service.http.proxy.socks5
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttpConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Credentials
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Checks that the app's HTTP clients use the network proxy, and that the web
 * pages of the two-factor methods load through it. The web views get the
 * proxy from the process-wide override of WebView, which the test clears.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class NetworkProxyAndroidTest {
    private val proxySetting = TestNetworkProxySetting()

    private val webViewProxy = AndroidWebViewProxy(proxySetting.state)

    private val target = TestHttpTarget()

    private val closeables = mutableListOf<AutoCloseable>(target, proxySetting)

    @After
    fun tearDown(): Unit = runBlocking {
        // Locked, the web views go back to the proxy settings of the device.
        proxySetting.lock()
        webViewProxy.apply()
        closeables.forEach(AutoCloseable::close)
    }

    @Test
    fun appHttpClientsUseTheNetworkProxy() {
        val koin = ApplicationProvider.getApplicationContext<Main>().koin
        val networkProxy = koin.get<KeyguardNetworkProxyJvm>()
        val okHttpClient = koin.get<OkHttpClient>()
        assertSame(networkProxy.proxySelector, okHttpClient.proxySelector)
        assertSame(networkProxy.proxyAuthenticator, okHttpClient.proxyAuthenticator)
        assertSame(networkProxy.socketFactory, okHttpClient.socketFactory)

        val engineConfig = koin.get<HttpClient>().engine.config as OkHttpConfig
        assertSame(okHttpClient, engineConfig.preconfigured)
    }

    @Test
    fun webViewLoadsThroughTheSocks5Proxy(): Unit = runBlocking {
        val proxy = TestSocksProxy().also(closeables::add)
        val config = applyOrSkip(socks5(proxy.port))

        val text = loadPage(config, "http://$PROXY_ONLY_HOST:${target.port}/")
        assertEquals("ok", text)
        assertTrue(PROXY_ONLY_HOST in proxy.domains, "The proxy did not resolve the host name.")
    }

    @Test
    fun webViewSendsTheCredentialsOfTheHttpProxy(): Unit = runBlocking {
        val proxy = TestHttpProxy(username = "user", password = "secret").also(closeables::add)
        val config = applyOrSkip(http(proxy.port, username = "user", password = "secret"))

        val text = loadPage(config, "http://$PROXY_ONLY_HOST:${target.port}/")
        assertEquals("ok", text)
        val (requestLine, authorization) = proxy.requests.last()
        assertEquals("GET http://$PROXY_ONLY_HOST:${target.port}/ HTTP/1.1", requestLine)
        assertEquals(Credentials.basic("user", "secret"), authorization)
    }

    @Test
    fun webViewDoesNotLoadThroughASocks5ProxyWithAPassword(): Unit = runBlocking {
        proxySetting.unlock(socks5(port = 1080, username = "user", password = "secret"))
        assertEquals(AndroidWebViewProxy.Result.Unsupported, webViewProxy.apply())
    }

    @Test
    fun webViewNeverLoadsAroundAnInvalidProxy(): Unit = runBlocking {
        // An IPv4 address out of range.
        proxySetting.unlock(http(port = 8080).copy(host = "192.168.0.257"))
        when (val result = webViewProxy.apply()) {
            // Newer WebViews throw on the proxy rule.
            AndroidWebViewProxy.Result.Unsupported -> Unit
            // Older ones accept it as a host name that never resolves. The
            // override has no loopback bypass, so only a direct connection
            // could reach the target.
            is AndroidWebViewProxy.Result.Ready -> {
                runCatching { loadPage(result.proxy, "http://127.0.0.1:${target.port}/") }
                assertEquals(0, target.connections.get(), "The web view connected to the target directly.")
            }
        }
    }

    /** Unlocks with the [config] and applies it; skips the test if the WebView can not use it. */
    private suspend fun applyOrSkip(config: NetworkProxyConfig): NetworkProxyConfig? {
        proxySetting.unlock(config)
        val result = webViewProxy.apply()
        assumeTrue("This WebView can not override the proxy.", result is AndroidWebViewProxy.Result.Ready)
        return (result as AndroidWebViewProxy.Result.Ready).proxy
    }

    /** Loads the [url] in a new web view that uses the [proxy]; returns the text of the page. */
    private suspend fun loadPage(
        proxy: NetworkProxyConfig?,
        url: String,
    ): String {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val text = CompletableDeferred<String>()
        var webView: WebView? = null
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext).apply {
                settings.javaScriptEnabled = true
                webViewClient = object : NetworkProxyWebViewClient(proxy) {
                    override fun onPageFinished(view: WebView, url: String) {
                        view.evaluateJavascript("document.body ? document.body.innerText : ''") { json ->
                            text.complete(json.removeSurrounding("\""))
                        }
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError,
                    ) {
                        if (request.isForMainFrame) {
                            val message = "Failed to load the page: ${error.errorCode} ${error.description}"
                            text.completeExceptionally(AssertionError(message))
                        }
                    }
                }
                loadUrl(url)
            }
        }
        return try {
            withTimeout(PAGE_TIMEOUT_MS) { text.await() }
        } finally {
            instrumentation.runOnMainSync { webView?.destroy() }
        }
    }

    private companion object {
        const val PAGE_TIMEOUT_MS = 30_000L
    }
}
