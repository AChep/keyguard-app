package com.artemchep.keyguard.common.service.googledrive

import com.artemchep.keyguard.feature.auth.oauth.LoopbackExchange
import com.artemchep.keyguard.feature.auth.oauth.LoopbackHandler
import com.artemchep.keyguard.feature.auth.oauth.LoopbackHttpResponse
import io.ktor.util.escapeHTML
import kotlinx.atomicfu.atomic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds

/** How a Google Drive file picker page ended. */
internal sealed interface GoogleDrivePickerOutcome {
    /** Drive itself gives the name of the file. */
    data class Picked(
        val fileId: String,
    ) : GoogleDrivePickerOutcome

    data object Cancelled : GoogleDrivePickerOutcome

    /** Google's picker did not load, or reported an error. */
    data object Failed : GoogleDrivePickerOutcome
}

/** The localized texts of the picker page. */
class GoogleDrivePickerTexts(
    val title: String,
    val loading: String,
    val done: String,
    val failed: String,
)

internal class GoogleDrivePickerPage(
    /** An access token of the account to pick from; the page gets it once. */
    val accessToken: String,
    /** A browser key of the Google Picker API. */
    val apiKey: String,
    /** The number of the Google Cloud project, which picked files are granted to. */
    val appId: String,
    val texts: GoogleDrivePickerTexts,
)

/**
 * Serves the picker page at `/<secret>`, and its access token at
 * `/<secret>/token`. The page reports how it ended to `/<secret>/done`;
 * with a `close` URI of an app's own scheme, the reply then redirects
 * there, which closes an auth tab or a web authentication session.
 *
 * The [secret] path keeps the token from other local processes, and the
 * Host check from other websites. The secret may still leak: Linux and
 * Windows pass the address to the browser in its command line. So the
 * token is served only once, to the first request, which the page sends
 * as soon as it loads; if another process takes it first, the picker fails
 * visibly. The page itself is served to every request, because some URL
 * openers fetch it to find its type.
 */
internal fun googleDrivePickerHandler(
    secret: String,
    page: GoogleDrivePickerPage,
): LoopbackHandler<GoogleDrivePickerOutcome> {
    val pagePath = "/$secret"
    val tokenPath = "$pagePath/token"
    val donePath = "$pagePath/done"
    // Servers may answer requests on several threads at once.
    val token = atomic<String?>(page.accessToken)
    return LoopbackHandler { request, origin ->
        when {
            request == null || request.method != "GET" || !request.isFor(origin) -> badRequest()
            request.path == pagePath -> LoopbackExchange(
                html(pickerHtml(page, tokenPath = tokenPath, donePath = donePath)),
            )

            request.path == tokenPath -> LoopbackExchange(tokenJson(token.getAndSet(null)))
            request.path == donePath -> {
                val query = request.query
                val outcome = query.toPickerOutcome()
                    ?: return@LoopbackHandler badRequest()
                val text = if (outcome is GoogleDrivePickerOutcome.Failed) page.texts.failed else page.texts.done
                val close = query["close"]?.takeIf(::isAppSchemeUri)
                val response = if (close != null) {
                    LoopbackHttpResponse(status = 302, location = close)
                } else {
                    html(messageHtml(page.texts.title, text))
                }
                LoopbackExchange(response, outcome)
            }

            else -> LoopbackExchange(LoopbackHttpResponse(status = 404))
        }
    }
}

/** The access token, or an error once a request has taken it. Every reply is `no-store`. */
private fun tokenJson(token: String?): LoopbackHttpResponse {
    if (token == null) return LoopbackHttpResponse(status = 410)
    val json = buildJsonObject { put("token", token) }
    return LoopbackHttpResponse(
        status = 200,
        contentType = "application/json",
        body = Json.encodeToString(JsonObject.serializer(), json).encodeToByteArray(),
    )
}

private fun badRequest() = LoopbackExchange<GoogleDrivePickerOutcome>(LoopbackHttpResponse(status = 400))

private fun html(text: String) = LoopbackHttpResponse(
    status = 200,
    contentType = "text/html; charset=utf-8",
    body = text.encodeToByteArray(),
)

private fun Map<String, String>.toPickerOutcome(): GoogleDrivePickerOutcome? {
    val id = get("id")
    return when {
        !id.isNullOrBlank() -> GoogleDrivePickerOutcome.Picked(fileId = id)
        get("cancel") != null -> GoogleDrivePickerOutcome.Cancelled
        get("error") != null -> GoogleDrivePickerOutcome.Failed
        else -> null
    }
}

private val APP_SCHEME_URI = Regex("^[a-z][a-z0-9+.-]*:/[^\\s\"'<>\\\\]*$")

private val WEB_SCHEMES = setOf("http", "https", "javascript", "data", "file", "blob", "about", "vbscript")

/** Only an app's own custom scheme closes the browser; never a web page. */
internal fun isAppSchemeUri(uri: String): Boolean =
    APP_SCHEME_URI.matches(uri) && uri.substringBefore(':') !in WEB_SCHEMES

private fun pickerHtml(
    page: GoogleDrivePickerPage,
    tokenPath: String,
    donePath: String,
): String {
    val config = buildJsonObject {
        put("tokenPath", tokenPath)
        put("apiKey", page.apiKey)
        put("appId", page.appId)
        put("done", donePath)
        put("loadTimeout", PICKER_LOAD_TIMEOUT.inWholeMilliseconds)
        putJsonObject("texts") {
            put("title", page.texts.title)
            put("loading", page.texts.loading)
        }
    }
    return """
        |<!doctype html>
        |<html><head><meta charset="utf-8">
        |<meta name="viewport" content="width=device-width, initial-scale=1">
        |<title>${page.texts.title.escapeHTML()}</title>
        |$PAGE_STYLE
        |</head><body>
        |<p id="status"></p>
        |<script>
        |const CONFIG = ${scriptJson(config)};
        |$PICKER_SCRIPT
        |</script>
        |<script async src="https://apis.google.com/js/api.js" onload="onApiLoad()" onerror="fail()"></script>
        |</body></html>
    """.trimMargin()
}

/** How long Google's script, and then its Picker module, may take to load. */
private val PICKER_LOAD_TIMEOUT = 30.seconds

/**
 * Shows Google's picker with the `CONFIG` of the page, and reports how it
 * ended. The token is served once, so the page asks for it first; when
 * another process took it, the picker fails. So does a load of Google's
 * script, or of its Picker module, that stalls.
 */
private val PICKER_SCRIPT = """
    document.getElementById('status').textContent = CONFIG.texts.loading;
    const tokenRequest = fetch(CONFIG.tokenPath, {cache: 'no-store'})
      .then((response) => (response.ok ? response.json() : Promise.reject(new Error(response.statusText))));
    const loadTimer = setTimeout(fail, CONFIG.loadTimeout);
    let finished = false;
    function finish(params) {
      if (finished) return;
      finished = true;
      const close = new URLSearchParams(location.search).get('close');
      if (close) params.set('close', close);
      location.replace(CONFIG.done + '?' + params.toString());
    }
    function fail() { finish(new URLSearchParams({error: '1'})); }
    function onPicked(data) {
      const action = data[google.picker.Response.ACTION];
      if (action === google.picker.Action.PICKED) {
        const doc = data[google.picker.Response.DOCUMENTS][0];
        finish(new URLSearchParams({id: doc[google.picker.Document.ID]}));
      } else if (action === google.picker.Action.CANCEL) {
        finish(new URLSearchParams({cancel: '1'}));
      } else if (action === google.picker.Action.ERROR) {
        fail();
      }
    }
    function showPicker(token) {
      const view = new google.picker.DocsView(google.picker.ViewId.DOCS)
        .setMode(google.picker.DocsViewMode.LIST)
        .setIncludeFolders(false)
        .setSelectFolderEnabled(false);
      new google.picker.PickerBuilder()
        .addView(view)
        .setTitle(CONFIG.texts.title)
        .setOAuthToken(token)
        .setDeveloperKey(CONFIG.apiKey)
        .setAppId(CONFIG.appId)
        .setCallback(onPicked)
        .build()
        .setVisible(true);
    }
    function createPicker() { tokenRequest.then((data) => showPicker(data.token)).catch(fail); }
    function onApiLoad() {
      gapi.load('picker', {callback: createPicker, onerror: fail, timeout: CONFIG.loadTimeout, ontimeout: fail});
      // The module load has a timeout of its own.
      clearTimeout(loadTimer);
    }
""".trimIndent()

private fun messageHtml(title: String, text: String): String = """
    |<!doctype html>
    |<html><head><meta charset="utf-8">
    |<meta name="viewport" content="width=device-width, initial-scale=1">
    |<title>${title.escapeHTML()}</title>
    |$PAGE_STYLE
    |</head><body><p>${text.escapeHTML()}</p></body></html>
""".trimMargin()

private const val PAGE_STYLE = "<style>body{font-family:system-ui,sans-serif;margin:2em}" +
    "@media (prefers-color-scheme: dark){body{background:#121212;color:#e6e6e6}}</style>"

/** JSON that can not end the script element it is in. */
private fun scriptJson(value: JsonObject): String = Json
    .encodeToString(JsonObject.serializer(), value)
    .replace("<", "\\u003c")
