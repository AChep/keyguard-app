package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ResolveContextTest {
    private fun resolveApp(
        editor: AutofillKeyboardEditor,
        vararg entries: FillContextEntry,
    ) = resolveContext(
        editor = editor,
        entries = entries.toList(),
        isBrowser = false,
        nowMs = editor.startedAtMs + 2_000L,
    )

    private fun fresh(
        webDomain: String?,
        packageName: String = APP,
        isBrowser: Boolean = false,
    ) = ContextResolution.Resolved(
        context(
            packageName = packageName,
            webDomain = webDomain,
            source = ContextSource.Fresh,
            isBrowser = isBrowser,
        ),
    )

    private val appOnly = ContextResolution.Resolved(context())

    @Test
    fun `fresh window accepts an entry 1000 ms before the start`() {
        val resolution = resolveApp(editor(), entry(STARTED_AT - 1_000L, webDomain = "example.com"))
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `fresh window rejects an entry 1001 ms before the start`() {
        val resolution = resolveApp(editor(), entry(STARTED_AT - 1_001L, webDomain = "example.com"))
        assertEquals(appOnly, resolution)
    }

    @Test
    fun `fresh window accepts an entry 1000 ms after the start`() {
        val resolution = resolveApp(editor(), entry(STARTED_AT + 1_000L, webDomain = "example.com"))
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `fresh window rejects an entry 1001 ms after the start`() {
        val resolution = resolveApp(editor(), entry(STARTED_AT + 1_001L, webDomain = "example.com"))
        assertEquals(appOnly, resolution)
    }

    @Test
    fun `entry near the input start is fresh when the panel shows later`() {
        // An app that focuses its field on start asks autofill at that
        // point, long before the user opens the panel.
        val resolution = resolveApp(
            editor(shownAtMs = STARTED_AT + 30_000L),
            entry(STARTED_AT + 40L, webDomain = "example.com"),
        )
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `entry near the panel showing is fresh long after the input start`() {
        // Chromium asks autofill when the panel shows.
        val shownAt = STARTED_AT + 30_000L
        listOf(shownAt - 1_000L, shownAt + 20L, shownAt + 1_000L).forEach { receivedAtMs ->
            val resolution = resolveContext(
                editor = editor(packageName = BROWSER, shownAtMs = shownAt),
                entries = listOf(entry(receivedAtMs, applicationId = BROWSER, webDomain = "github.com")),
                isBrowser = true,
                nowMs = shownAt + 1_100L,
            )
            assertEquals(fresh("github.com", packageName = BROWSER, isBrowser = true), resolution)
        }
    }

    @Test
    fun `entry far from both the input start and the panel showing is stale`() {
        val shownAt = STARTED_AT + 30_000L
        listOf(STARTED_AT + 1_001L, shownAt - 1_001L, shownAt + 1_001L).forEach { receivedAtMs ->
            val resolution = resolveApp(
                editor(shownAtMs = shownAt),
                entry(receivedAtMs, webDomain = "example.com"),
            )
            assertEquals(appOnly, resolution, "receivedAtMs=$receivedAtMs")
        }
    }

    @Test
    fun `browser pending is measured from the later of the input start and the panel showing`() {
        val shownAt = STARTED_AT + 30_000L
        val editor = editor(packageName = BROWSER, shownAtMs = shownAt)
        fun resolveAt(nowMs: Long) = resolveContext(
            editor = editor,
            entries = emptyList(),
            isBrowser = true,
            nowMs = nowMs,
        )
        assertEquals(ContextResolution.Pending(untilMs = shownAt + 700L), resolveAt(shownAt))
        assertEquals(ContextResolution.Pending(untilMs = shownAt + 700L), resolveAt(shownAt + 699L))
        assertEquals(ContextResolution.SiteUnknown, resolveAt(shownAt + 700L))
    }

    @Test
    fun `browser pending is measured from the input start when the panel showed first`() {
        // The panel stays shown and the next field starts.
        val editor = editor(packageName = BROWSER, shownAtMs = STARTED_AT - 5_000L)
        val resolution = resolveContext(
            editor = editor,
            entries = emptyList(),
            isBrowser = true,
            nowMs = STARTED_AT,
        )
        assertEquals(ContextResolution.Pending(untilMs = STARTED_AT + 700L), resolution)
    }

    @Test
    fun `entry of another package is never fresh`() {
        val resolution = resolveApp(
            editor(),
            entry(STARTED_AT, applicationId = "com.example.other", webDomain = "example.com"),
        )
        assertEquals(appOnly, resolution)
    }

    @Test
    fun `entry of another host view is rejected`() {
        val resolution = resolveApp(
            editor(hostViewId = 7),
            entry(STARTED_AT, webDomain = "example.com", hostViewIds = setOf(8, 9)),
        )
        assertEquals(appOnly, resolution)
    }

    @Test
    fun `entry of the same host view is accepted`() {
        val resolution = resolveApp(
            editor(hostViewId = 7),
            entry(STARTED_AT, webDomain = "example.com", hostViewIds = setOf(7, 9)),
        )
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `host view check is skipped when the editor id is unknown`() {
        val resolution = resolveApp(
            editor(hostViewId = null),
            entry(STARTED_AT, webDomain = "example.com", hostViewIds = setOf(8)),
        )
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `host view check is skipped when the entry ids are unknown`() {
        val resolution = resolveApp(
            editor(hostViewId = 7),
            entry(STARTED_AT, webDomain = "example.com", hostViewIds = emptySet()),
        )
        assertEquals(fresh("example.com"), resolution)
    }

    @Test
    fun `newest qualifying entry wins`() {
        val resolution = resolveApp(
            editor(hostViewId = 7),
            entry(STARTED_AT + 50L, webDomain = "newest.example", hostViewIds = setOf(7)),
            // Newer, but of another host view.
            entry(STARTED_AT + 60L, webDomain = "other-view.example", hostViewIds = setOf(8)),
            entry(STARTED_AT - 500L, webDomain = "older.example", hostViewIds = setOf(7)),
            // Newer, but of another package.
            entry(STARTED_AT + 70L, applicationId = "com.example.other", webDomain = "other.example"),
        )
        assertEquals(fresh("newest.example"), resolution)
    }

    @Test
    fun `non-browser app with no fresh entry falls back to the app`() {
        val resolution = resolveContext(
            editor = editor(),
            entries = emptyList(),
            isBrowser = false,
            nowMs = STARTED_AT,
        )
        assertEquals(appOnly, resolution)
    }

    @Test
    fun `browser is pending until 700 ms after the start`() {
        val editor = editor(packageName = BROWSER)
        listOf(STARTED_AT, STARTED_AT + 699L).forEach { nowMs ->
            val resolution = resolveContext(
                editor = editor,
                entries = emptyList(),
                isBrowser = true,
                nowMs = nowMs,
            )
            assertEquals(ContextResolution.Pending(untilMs = STARTED_AT + 700L), resolution)
        }
    }

    @Test
    fun `browser site is unknown from 700 ms after the start`() {
        val resolution = resolveContext(
            editor = editor(packageName = BROWSER),
            entries = emptyList(),
            isBrowser = true,
            nowMs = STARTED_AT + 700L,
        )
        assertEquals(ContextResolution.SiteUnknown, resolution)
    }

    @Test
    fun `late fresh entry upgrades an unknown browser site`() {
        val resolution = resolveContext(
            editor = editor(packageName = BROWSER),
            entries = listOf(
                entry(STARTED_AT + 900L, applicationId = BROWSER, webDomain = "github.com"),
            ),
            isBrowser = true,
            nowMs = STARTED_AT + 950L,
        )
        assertEquals(fresh("github.com", packageName = BROWSER, isBrowser = true), resolution)
    }

    @Test
    fun `fresh browser entry with no website means the site is unknown`() {
        val resolution = resolveContext(
            editor = editor(packageName = BROWSER),
            entries = listOf(entry(STARTED_AT + 20L, applicationId = BROWSER, webDomain = null)),
            isBrowser = true,
            nowMs = STARTED_AT + 30L,
        )
        assertEquals(ContextResolution.SiteUnknown, resolution)
    }

    @Test
    fun `stale entry from a page load is rejected`() {
        // Firefox sends its request when the page loads, long before a field gets focus.
        val firefox = "org.mozilla.firefox"
        val resolution = resolveContext(
            editor = editor(packageName = firefox, hostViewId = 3),
            entries = listOf(
                entry(
                    receivedAtMs = STARTED_AT - 20_000L,
                    applicationId = firefox,
                    webDomain = "github.com",
                    hostViewIds = setOf(3),
                ),
            ),
            isBrowser = true,
            nowMs = STARTED_AT + 800L,
        )
        assertEquals(ContextResolution.SiteUnknown, resolution)
    }

    @Test
    fun `web view of the fill request is carried into the context`() {
        listOf(true, false, null).forEach { webView ->
            val resolution = resolveApp(
                editor(),
                entry(STARTED_AT + 20L, webDomain = "example.com", webView = webView),
            )
            val context = assertIs<ContextResolution.Resolved>(resolution).context
            assertEquals(webView, context.webView)
        }
    }

    @Test
    fun `app context has no web view`() {
        val resolution = resolveApp(editor())
        assertEquals(null, assertIs<ContextResolution.Resolved>(resolution).context.webView)
    }

    @Test
    fun `a native browser form requires a fresh request for this exact editor`() {
        val native = entry(STARTED_AT, applicationId = BROWSER, hostViewIds = setOf(42))
            .copy(isNativeForm = true)
        fun resolve(fieldId: Int?, request: FillContextEntry) = resolveContext(
            editor = editor(packageName = BROWSER, hostViewId = fieldId),
            entries = listOf(request),
            isBrowser = true,
            nowMs = STARTED_AT + 2_000L,
        )

        val browser = assertIs<ContextResolution.Resolved>(resolve(42, native)).context
        assertEquals(BROWSER, browser.packageName)
        assertEquals(false, browser.canCarry)
        assertEquals(true, browser.key.isNativeBrowserForm)
        assertEquals(ContextResolution.SiteUnknown, resolve(null, native))
        assertEquals(ContextResolution.SiteUnknown, resolve(43, native))
        assertEquals(ContextResolution.SiteUnknown, resolve(42, native.copy(hostViewIds = emptySet())))
        assertEquals(ContextResolution.SiteUnknown, resolve(42, native.copy(webView = true)))
        assertEquals(ContextResolution.SiteUnknown, resolve(42, native.copy(webScheme = "https")))
        assertEquals(ContextResolution.SiteUnknown, resolve(42, native.copy(isNativeForm = false)))
        val page = assertIs<ContextResolution.Resolved>(resolve(42, native.copy(webDomain = "example.org")))
        assertEquals(false, page.context.isNativeBrowserForm)
    }

    @Test
    fun `context key is the package and the website`() {
        assertEquals(
            ContextKey(packageName = BROWSER, webDomain = "github.com"),
            context(
                packageName = BROWSER,
                webDomain = "github.com",
                source = ContextSource.Sticky,
                isBrowser = true,
            ).key,
        )
    }
}
