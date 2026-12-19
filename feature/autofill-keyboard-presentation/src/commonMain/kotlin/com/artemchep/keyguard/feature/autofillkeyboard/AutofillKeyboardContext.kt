package com.artemchep.keyguard.feature.autofillkeyboard

/**
 * A fill request may arrive up to this long before its field's input
 * starts or its panel shows.
 */
private const val FRESH_BEFORE_MS = 1000L

/**
 * A fill request may arrive up to this long after its field's input
 * starts or its panel shows.
 */
private const val FRESH_AFTER_MS = 1000L

/**
 * How long a browser field waits for its fill request, from the later of
 * its input start and its panel showing, before the site is unknown.
 */
private const val BROWSER_PENDING_MS = 700L

/**
 * One fill request that autofill received: a mirror of the fill context
 * store's record. Holds no values.
 */
data class FillContextEntry(
    val applicationId: String?,
    val webDomain: String?,
    val webScheme: String?,
    val webView: Boolean?,
    /**
     * The view ids of the request's focused field and parsed fields, on
     * Android 16 and newer. Empty when unknown.
     */
    val hostViewIds: Set<Int>,
    /** When the request arrived, on the clock of [AutofillKeyboardEditor.startedAtMs]. */
    val receivedAtMs: Long,
    val isNativeForm: Boolean = false,
    /** HTML or renderer evidence may be the only indication of a web form. */
    val isWebForm: Boolean = false,
)

/** Where a context came from. */
enum class ContextSource {
    /** A fill request that arrived around the time the field's input started. */
    Fresh,

    /** The context of an earlier field, see [CarriedContexts]. */
    Sticky,

    /** The app alone, with no website. */
    App,

    /**
     * No context: the browser's website is unknown, and the user picked
     * the item in Keyguard.
     */
    Manual,
}

/** The app or website the focused field belongs to. */
data class AutofillKeyboardContext(
    val packageName: String,
    val webDomain: String?,
    val webScheme: String?,
    /** The website is in a web view, as the fill request tells. Null if no request told. */
    val webView: Boolean?,
    val source: ContextSource,
    val isBrowser: Boolean,
    val isNativeBrowserForm: Boolean = false,
    val isWebForm: Boolean = false,
) {
    companion object {
        /**
         * The context of an item the user picked in Keyguard for the
         * browser [packageName] while its website is unknown.
         */
        fun manual(packageName: String) = AutofillKeyboardContext(
            packageName = packageName,
            webDomain = null,
            webScheme = null,
            webView = null,
            source = ContextSource.Manual,
            isBrowser = true,
        )
    }

    /**
     * The context may carry over to another field, see [CarriedContexts]:
     * only a context from a fill request does.
     */
    val canCarry: Boolean
        get() = when (source) {
            ContextSource.Fresh,
            ContextSource.Sticky,
            -> !isNativeBrowserForm

            ContextSource.App,
            ContextSource.Manual,
            -> false
        }

    /** The key of the user's selection and re-prompt grants in this context. */
    val key: ContextKey
        get() = ContextKey(
            packageName = packageName,
            webDomain = webDomain,
            isNativeBrowserForm = isNativeBrowserForm,
        )
}

data class ContextKey(
    val packageName: String,
    val webDomain: String?,
    // A manual pick for an unidentified page is separate from the browser's own account.
    val isNativeBrowserForm: Boolean = false,
)

sealed interface ContextResolution {
    /** A browser field whose fill request may still arrive. Resolve again at [untilMs]. */
    data class Pending(
        val untilMs: Long,
    ) : ContextResolution

    /** A browser field with no known website. */
    data object SiteUnknown : ContextResolution

    data class Resolved(
        val context: AutofillKeyboardContext,
    ) : ContextResolution
}

/**
 * Finds the app or website of the [editor]'s field.
 *
 * @param entries the fill requests autofill received, newest first.
 * @param carried the contexts of earlier fields, see [CarriedContexts].
 * @param windowShownAtMs when the keyboard window was last shown, or null
 * while it is hidden.
 */
fun resolveContext(
    editor: AutofillKeyboardEditor,
    entries: List<FillContextEntry>,
    isBrowser: Boolean,
    nowMs: Long,
    carried: CarriedContexts = CarriedContexts(),
    windowShownAtMs: Long? = null,
): ContextResolution {
    val fresh = entries
        .filter { entry -> entry.isFreshFor(editor) }
        .maxByOrNull { entry -> entry.receivedAtMs }
    val stuck = carried.contextFor(editor, windowShownAtMs)
    val pendingUntilMs = maxOf(editor.startedAtMs, editor.shownAtMs ?: editor.startedAtMs) +
        BROWSER_PENDING_MS
    return when {
        fresh != null -> resolveFresh(editor, fresh, isBrowser)
        stuck != null -> ContextResolution.Resolved(
            context = stuck.copy(source = ContextSource.Sticky),
        )

        !isBrowser -> ContextResolution.Resolved(
            context = AutofillKeyboardContext(
                packageName = editor.packageName,
                webDomain = null,
                webScheme = null,
                webView = null,
                source = ContextSource.App,
                isBrowser = false,
            ),
        )

        nowMs < pendingUntilMs -> ContextResolution.Pending(untilMs = pendingUntilMs)
        else -> ContextResolution.SiteUnknown
    }
}

private fun resolveFresh(
    editor: AutofillKeyboardEditor,
    entry: FillContextEntry,
    isBrowser: Boolean,
): ContextResolution {
    val browserWithoutSite = isBrowser && entry.webDomain == null
    val nativeBrowser = browserWithoutSite && entry.matchesNativeField(editor)
    if (browserWithoutSite && !nativeBrowser) return ContextResolution.SiteUnknown

    return ContextResolution.Resolved(
        context = AutofillKeyboardContext(
            packageName = editor.packageName,
            webDomain = entry.webDomain,
            webScheme = entry.webScheme,
            webView = entry.webView,
            source = ContextSource.Fresh,
            isBrowser = isBrowser,
            isNativeBrowserForm = nativeBrowser,
            isWebForm = entry.isWebForm,
        ),
    )
}

// A timestamp alone cannot distinguish a browser's login from the next page.
private fun FillContextEntry.matchesNativeField(editor: AutofillKeyboardEditor): Boolean {
    val native = isNativeForm && !isWebForm && webScheme == null && webView != true
    return native && editor.hostViewId != null && editor.hostViewId in hostViewIds
}

/**
 * Native and WebView apps ask autofill when their field gets focus, around
 * the input start. Chromium asks when the panel shows, which may be long
 * after the input of a field that the page focused on load started.
 */
private fun FillContextEntry.isFreshFor(editor: AutofillKeyboardEditor): Boolean {
    fun isNear(atMs: Long) = receivedAtMs in (atMs - FRESH_BEFORE_MS)..(atMs + FRESH_AFTER_MS)
    val fresh = isNear(editor.startedAtMs) ||
        editor.shownAtMs?.let(::isNear) == true
    return applicationId == editor.packageName &&
        fresh &&
        isSameHostView(editor.hostViewId, hostViewIds)
}

/** View ids are only compared when both sides know them. */
internal fun isSameHostView(
    hostViewId: Int?,
    hostViewIds: Set<Int>,
): Boolean = hostViewId == null || hostViewIds.isEmpty() || hostViewId in hostViewIds
