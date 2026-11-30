package com.artemchep.keyguard.feature.auth.bitwarden.twofactor

import android.annotation.SuppressLint
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ClientCertRequest
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.annotation.Keep
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import arrow.core.left
import arrow.core.right
import com.artemchep.keyguard.android.webview.AndroidWebViewProxy
import com.artemchep.keyguard.android.webview.NetworkProxyWebViewClient
import com.artemchep.keyguard.common.model.NetworkProxyConfig
import com.artemchep.keyguard.provider.bitwarden.transport.MutualTlsSystemIdentities
import com.artemchep.keyguard.provider.bitwarden.transport.WebClientCertificate
import com.artemchep.keyguard.provider.bitwarden.transport.loadIdentity
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.util.DividerColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.currentKoinScope

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun ColumnScope.LoginOtpScreenContentFido2WebAuthnWebView(
    screenScope: LoginOtpScreenScope,
    state: BitwardenLoginTwofaState.Fido2WebAuthn,
) {
    val updatedCallbackUrls by rememberUpdatedState(state.callbackUrls)
    val updatedOnComplete by rememberUpdatedState(state.onComplete)

    BaseWebView(
        modifier = Modifier,
        factory = { proxy ->
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            webViewClient = object : NetworkProxyWebViewClient(proxy) {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val handled = run {
                        val url = request?.url
                            ?: return@run false
                        overrideRequest(url)
                    }
                    return handled || super.shouldOverrideUrlLoading(view, request)
                }

                private fun overrideRequest(uri: Uri): Boolean {
                    val shouldBeHandled = run {
                        updatedCallbackUrls.any { callbackUrl ->
                            val expected = Uri.parse(callbackUrl)
                            uri.scheme == expected.scheme && uri.authority == expected.authority &&
                                uri.path.orEmpty() == expected.path.orEmpty()
                        }
                    }
                    if (shouldBeHandled) run {
                        val callback = updatedOnComplete
                            ?: return@run
                        val data = uri.getQueryParameter("data")
                        if (data != null) {
                            val result = data.right()
                            callback(result)
                            return@run
                        }

                        val error = uri.getQueryParameter("error")
                            ?: "Something went wrong"
                        val result = RuntimeException(error).left()
                        callback(result)
                    }
                    return shouldBeHandled
                }
            }
        },
        url = state.authUrl,
    )
}

@Composable
actual fun ColumnScope.LoginOtpScreenContentFido2WebAuthnBrowser(
    screenScope: LoginOtpScreenScope,
    state: BitwardenLoginTwofaState.Fido2WebAuthn,
) {
    val updatedOnClick by rememberUpdatedState(state.onBrowser)
    Button(
        modifier = Modifier
            .padding(horizontal = Dimens.buttonHorizontalPadding),
        colors = ButtonDefaults.filledTonalButtonColors(),
        elevation = ButtonDefaults.filledTonalButtonElevation(),
        enabled = updatedOnClick != null,
        onClick = {
            updatedOnClick?.invoke()
        },
    ) {
        Text(stringResource(Res.string.fido2_browser_action))
    }
    ExpandedIfNotEmpty(state.error) { error ->
        Column {
            Spacer(
                modifier = Modifier
                    .height(16.dp),
            )
            Text(
                modifier = Modifier
                    .padding(horizontal = Dimens.horizontalPadding),
                text = error,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
    // TODO: Should we show the warning?
//    Spacer(
//        modifier = Modifier
//            .height(32.dp),
//    )
//    Icon(
//        modifier = Modifier
//            .padding(horizontal = Dimens.horizontalPadding),
//        imageVector = Icons.Outlined.Info,
//        contentDescription = null,
//        tint = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
//    )
//    Spacer(
//        modifier = Modifier
//            .height(16.dp),
//    )
//    Text(
//        modifier = Modifier
//            .padding(horizontal = Dimens.horizontalPadding),
//        text = stringResource(
//            Res.string.fido2webauthn_bitwarden_web_vault_version_warning_note,
//            "2023.7.1",
//        ),
//        style = MaterialTheme.typography.bodyMedium,
//        color = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
//    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun ColumnScope.LoginOtpScreenContentDuoWebView(
    screenScope: LoginOtpScreenScope,
    state: BitwardenLoginTwofaState.Duo,
) {
    val updatedOnComplete by rememberUpdatedState(state.onComplete)
    val clientCertificate = state.clientCertificate
    // Bound only on some platforms. Resolve once: Koin reports a missing binding by throwing.
    val systemIdentities = with(currentKoinScope()) {
        remember(this) { getOrNull<MutualTlsSystemIdentities>() }
    }
    val scope = rememberCoroutineScope()
    BaseWebView(
        modifier = Modifier
            .fillMaxWidth()
            .height(400.dp),
        factory = { proxy ->
            fun createJsInjector(js: String) =
                """javascript:(function () { $js })()"""

            val jsBridgeTag = "keyguardAndroidBridge"
            val jsBridge = JsWebViewDuoBridge { data ->
                val result = data.right()
                updatedOnComplete?.invoke(result)
            }

            val jsCode = """
                window.invokeCSharpAction = function (data) {
                    $jsBridgeTag.onSuccess("" + data);
                };
            """.trimIndent()
            val jsInjector = createJsInjector(jsCode)

            addJavascriptInterface(jsBridge, jsBridgeTag)

            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            webViewClient = object : NetworkProxyWebViewClient(proxy) {
                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    view?.loadUrl(jsInjector)
                    super.onPageCommitVisible(view, url)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.loadUrl(jsInjector)
                    super.onPageFinished(view, url)
                }

                override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest) {
                    scope.launch {
                        request.answer(clientCertificate, systemIdentities)
                    }
                }
            }
        },
        url = state.authUrl,
    )
}

/**
 * Presents the account's certificate to the account's servers only;
 * the Duo frame that the connector page embeds must not get it.
 */
private suspend fun ClientCertRequest.answer(
    certificate: WebClientCertificate?,
    systemIdentities: MutualTlsSystemIdentities?,
) {
    var answered = false
    try {
        val identity = certificate
            ?.takeIf { it.permits(host, port) }
            ?.let {
                // Reading the system's certificate store blocks.
                withContext(Dispatchers.IO) {
                    runCatching { it.mutualTls.loadIdentity(systemIdentities) }.getOrNull()
                }
            }
        if (identity != null) {
            proceed(identity.privateKey, identity.chain)
        } else {
            cancel()
        }
        answered = true
    } finally {
        if (!answered) {
            cancel()
        }
    }
}

@Keep
private class JsWebViewDuoBridge(
    private val onSuccess: (String) -> Unit,
) {
    // Called by the JavaScript of the
    // Duo page connector.
    @JavascriptInterface
    fun onSuccess(data: String) = onSuccess.invoke(data)
}

/**
 * Shows the page of the [url] in a web view, once the web views use the
 * network proxy. The [factory] gets the proxy, to answer its requests
 * for credentials; `null` for the platform's proxy settings.
 */
@Composable
private fun BaseWebView(
    modifier: Modifier = Modifier,
    url: String,
    factory: WebView.(NetworkProxyConfig?) -> Unit,
) {
    val webViewProxy = with(currentKoinScope()) {
        remember(this) { get<AndroidWebViewProxy>() }
    }
    val proxyResult by produceState<AndroidWebViewProxy.Result?>(null, webViewProxy) {
        value = webViewProxy.apply()
    }
    when (val result = proxyResult) {
        // Never load the page before the proxy is set.
        null -> Unit
        AndroidWebViewProxy.Result.Unsupported -> {
            Text(
                modifier = Modifier
                    .padding(horizontal = Dimens.horizontalPadding),
                text = stringResource(Res.string.network_proxy_webview_unsupported),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        is AndroidWebViewProxy.Result.Ready -> BaseWebView(
            modifier = modifier,
            url = url,
            proxy = result.proxy,
            factory = factory,
        )
    }
}

@Composable
private fun BaseWebView(
    modifier: Modifier,
    url: String,
    proxy: NetworkProxyConfig?,
    factory: WebView.(NetworkProxyConfig?) -> Unit,
) {
    val shape = MaterialTheme.shapes.extraLarge
    AndroidView(
        modifier = modifier
            .padding(8.dp)
            .clip(shape)
            .border(Dp.Hairline, DividerColor, shape),
        factory = { context ->
            WebView(context).apply {
                settings.apply {
                    javaScriptEnabled = true
                }

                factory(this, proxy)
                tag = url
                // The web view remembers which certificate it presented to a
                // server; a replaced or removed certificate must not reuse it.
                WebView.clearClientCertPreferences {
                    loadUrl(url)
                }
            }
        },
        update = { webView ->
            val prevUrl = webView.tag
            if (prevUrl != url) {
                webView.loadUrl(url)
            }
        },
    )
}
