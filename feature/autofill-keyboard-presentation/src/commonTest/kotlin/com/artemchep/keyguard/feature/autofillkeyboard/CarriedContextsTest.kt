package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

private const val ENDED_AT = STARTED_AT + 60_000L

private const val WINDOW_SHOWN_AT = 50_000L

class CarriedContextsTest {
    @Test
    fun `sticky context carries over to the next field while the window is shown`() {
        val carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT)
        val resolution = resolveNextBrowserField(carried, windowShownAtMs = WINDOW_SHOWN_AT)
        val expected = context(
            packageName = BROWSER,
            webDomain = "github.com",
            source = ContextSource.Sticky,
            isBrowser = true,
        )
        assertEquals(ContextResolution.Resolved(expected), resolution)
    }

    @Test
    fun `sticky context carries over again from a sticky field`() {
        val first = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT)
        val second = resolveNextBrowserField(first, windowShownAtMs = WINDOW_SHOWN_AT)
        val carried = first.afterResolved(second, nextBrowserField(), WINDOW_SHOWN_AT)
        val third = resolveNextBrowserField(carried, windowShownAtMs = WINDOW_SHOWN_AT)
        assertEquals(second, third)
    }

    @Test
    fun `sticky context is reset once the window was hidden`() {
        val carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT)
        // Hidden now.
        assertEquals(
            ContextResolution.SiteUnknown,
            resolveNextBrowserField(carried, windowShownAtMs = null),
        )
        // Hidden and then shown again, also by another keyboard service.
        assertEquals(
            ContextResolution.SiteUnknown,
            resolveNextBrowserField(carried, windowShownAtMs = 90_000L),
        )
    }

    @Test
    fun `sticky context never carries over to another package`() {
        val resolution = resolveNextBrowserField(
            carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT),
            windowShownAtMs = WINDOW_SHOWN_AT,
            packageName = "com.example.other",
        )
        assertEquals(ContextResolution.SiteUnknown, resolution)
    }

    @Test
    fun `sticky context never carries over to another host view`() {
        val resolution = resolveNextBrowserField(
            carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT),
            windowShownAtMs = WINDOW_SHOWN_AT,
            hostViewId = 8,
        )
        assertEquals(ContextResolution.SiteUnknown, resolution)
    }

    @Test
    fun `sticky host view check is skipped when an id is unknown`() {
        val resolution = resolveNextBrowserField(
            carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT, hostViewId = null),
            windowShownAtMs = WINDOW_SHOWN_AT,
            hostViewId = 8,
        )
        assertEquals(ContextSource.Sticky, assertIs<ContextResolution.Resolved>(resolution).context.source)
    }

    @Test
    fun `fresh entry replaces the sticky context`() {
        val nextStart = STARTED_AT + 5_000L
        val resolution = resolveContext(
            editor = editor(packageName = BROWSER, startedAtMs = nextStart, hostViewId = 7),
            entries = listOf(entry(nextStart + 30L, applicationId = BROWSER, webDomain = "gitlab.com")),
            isBrowser = true,
            nowMs = nextStart + 40L,
            carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT),
            windowShownAtMs = WINDOW_SHOWN_AT,
        )
        assertEquals(fresh("gitlab.com", packageName = BROWSER, isBrowser = true), resolution)
    }

    @Test
    fun `only a context from a fill request becomes sticky`() {
        val editor = editor(hostViewId = 7)
        listOf(
            ContextResolution.Resolved(context()),
            ContextResolution.SiteUnknown,
            ContextResolution.Pending(untilMs = 1L),
        ).forEach { resolution ->
            assertNull(CarriedContexts().afterResolved(resolution, editor, WINDOW_SHOWN_AT).sticky)
        }
        assertEquals(
            StickyContext(
                context = context(webDomain = "example.com", source = ContextSource.Fresh),
                hostViewId = 7,
                windowShownAtMs = WINDOW_SHOWN_AT,
            ),
            CarriedContexts().afterResolved(fresh("example.com"), editor, WINDOW_SHOWN_AT).sticky,
        )
    }

    @Test
    fun `no context becomes sticky while the window is hidden`() {
        assertNull(CarriedContexts().afterResolved(fresh("example.com"), editor(), windowShownAtMs = null).sticky)
    }

    @Test
    fun `window hidden drops the sticky context and keeps the round trip`() {
        val carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT)
            .copy(roundTrip = githubRoundTrip())
        assertEquals(CarriedContexts(roundTrip = githubRoundTrip()), carried.afterWindowHidden())
    }

    @Test
    fun `web view is carried over to the next field`() {
        val resolution = resolveNextBrowserField(
            carried = browserSticky(windowShownAtMs = WINDOW_SHOWN_AT),
            windowShownAtMs = WINDOW_SHOWN_AT,
        )
        assertEquals(true, assertIs<ContextResolution.Resolved>(resolution).context.webView)
    }

    @Test
    fun `round trip context is used for the same field within 30 s after the end`() {
        listOf(ENDED_AT, ENDED_AT + 30_000L).forEach { startedAtMs ->
            assertEquals(returned, resolveReturn(returningEditor(startedAtMs = startedAtMs)))
        }
        // The field kept its input from before the end, and the user
        // tapped it again.
        val reTapped = returningEditor(
            startedAtMs = ENDED_AT - 300L,
            shownAtMs = ENDED_AT + 2_000L,
        )
        assertEquals(returned, resolveReturn(reTapped))
    }

    @Test
    fun `a native browser pick returns only to the same identified editor`() {
        val original = editor(packageName = BROWSER, hostViewId = 7)
        val native = context(packageName = BROWSER, source = ContextSource.Fresh, isBrowser = true)
            .copy(isNativeBrowserForm = true)
        val carried = CarriedContexts().afterScreenOpened(native, original).afterScreenClosed(ENDED_AT)
        val editor = returningEditor()
        val result = resolveReturn(editor, carried = carried, windowShownAtMs = ENDED_AT)
        assertEquals(native.key, assertIs<ContextResolution.Resolved>(result).context.key)
        val after = carried.afterResolved(result, editor, ENDED_AT)
        assertEquals(result, resolveReturn(editor, carried = after, windowShownAtMs = ENDED_AT))
        val next = editor.copy(inputSessionId = editor.inputSessionId + 1)
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(next, carried = after, windowShownAtMs = ENDED_AT))
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(editor, carried = after.afterWindowHidden()))
        for (other in listOf(
            editor.copy(hostViewId = null),
            editor.copy(hostViewId = 8),
            editor.copy(packageName = APP),
            editor.copy(startedAtMs = ENDED_AT + 30_001L),
        )) {
            assertEquals(ContextResolution.SiteUnknown, resolveReturn(other, carried = carried))
        }
        val page = entry(ENDED_AT, applicationId = BROWSER, webDomain = "example.org")
        assertEquals(fresh("example.org", BROWSER, true), resolveReturn(editor, page, carried = carried))
        val unknown = entry(ENDED_AT, applicationId = BROWSER)
        val superseded = resolveReturn(editor, unknown, carried = carried)
        assertEquals(ContextResolution.SiteUnknown, superseded)
        assertNull(carried.afterResolved(superseded, editor, ENDED_AT).roundTrip)
    }

    @Test
    fun `round trip context is not used before the end`() {
        val editor = returningEditor(startedAtMs = ENDED_AT - 1L, shownAtMs = ENDED_AT - 1L)
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(editor))
    }

    @Test
    fun `round trip context is not used while the screen is open`() {
        val carried = CarriedContexts(roundTrip = githubRoundTrip(endedAtMs = null))
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(returningEditor(), carried = carried))
    }

    @Test
    fun `round trip context is not used after 30 s`() {
        val editor = returningEditor(startedAtMs = ENDED_AT + 30_001L)
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(editor))
    }

    @Test
    fun `round trip context is not used for another package`() {
        val editor = returningEditor(packageName = "com.example.other")
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(editor))
    }

    @Test
    fun `round trip context is not used for another host view`() {
        val editor = returningEditor(hostViewId = 8)
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(editor))
    }

    @Test
    fun `round trip host view check is skipped when an id is unknown`() {
        assertEquals(returned, resolveReturn(returningEditor(hostViewId = null)))
        assertEquals(
            returned,
            resolveReturn(
                returningEditor(hostViewId = 8),
                carried = CarriedContexts(roundTrip = githubRoundTrip(hostViewId = null)),
            ),
        )
    }

    @Test
    fun `only a round trip context from a fill request is used`() {
        listOf(ContextSource.Manual, ContextSource.App).forEach { source ->
            val roundTrip = githubRoundTrip().copy(
                context = context(packageName = BROWSER, source = source, isBrowser = true),
            )
            val resolution = resolveReturn(returningEditor(), carried = CarriedContexts(roundTrip = roundTrip))
            assertEquals(ContextResolution.SiteUnknown, resolution, "source=$source")
        }
    }

    @Test
    fun `fresh entry wins over the round trip context`() {
        val resolution = resolveReturn(
            returningEditor(),
            entry(ENDED_AT + 30L, applicationId = BROWSER, webDomain = "gitlab.com"),
        )
        assertEquals(fresh("gitlab.com", packageName = BROWSER, isBrowser = true), resolution)
    }

    @Test
    fun `sticky context wins over the round trip context`() {
        val sticky = StickyContext(
            context = context(
                packageName = BROWSER,
                webDomain = "gitlab.com",
                source = ContextSource.Fresh,
                isBrowser = true,
            ),
            hostViewId = 7,
            windowShownAtMs = WINDOW_SHOWN_AT,
        )
        val carried = CarriedContexts(sticky = sticky, roundTrip = githubRoundTrip())
        val resolution = resolveReturn(returningEditor(), carried = carried, windowShownAtMs = WINDOW_SHOWN_AT)
        assertEquals("gitlab.com", assertIs<ContextResolution.Resolved>(resolution).context.webDomain)
    }

    @Test
    fun `round trip context becomes sticky for the next field`() {
        val windowShownAt = ENDED_AT + 2_000L
        val username = returningEditor(startedAtMs = ENDED_AT + 500L)
        val carried = CarriedContexts(roundTrip = githubRoundTrip())
        val resolution = resolveReturn(username, carried = carried, windowShownAtMs = windowShownAt)
        assertEquals(returned, resolution)
        // The round trip is used up.
        val after = carried.afterResolved(resolution, username, windowShownAt)
        assertEquals(
            CarriedContexts(
                sticky = StickyContext(
                    context = returned.context,
                    hostViewId = 7,
                    windowShownAtMs = windowShownAt,
                ),
            ),
            after,
        )
        // NEXT to the password, after the round trip would have run out.
        val password = returningEditor(startedAtMs = ENDED_AT + 40_000L)
        val next = resolveContext(
            editor = password,
            entries = emptyList(),
            isBrowser = true,
            nowMs = password.startedAtMs + 800L,
            carried = after,
            windowShownAtMs = windowShownAt,
        )
        assertEquals(returned, next)
    }

    @Test
    fun `round trip is kept for a field elsewhere`() {
        val carried = CarriedContexts(roundTrip = githubRoundTrip())
        val elsewhere = editor(packageName = APP, hostViewId = 3)
        val after = carried.afterResolved(fresh("example.com"), elsewhere, WINDOW_SHOWN_AT)
        assertEquals(githubRoundTrip(), after.roundTrip)
    }

    @Test
    fun `round trip is kept while its field resolves with the window hidden`() {
        val carried = CarriedContexts(roundTrip = githubRoundTrip())
        val after = carried.afterResolved(returned, returningEditor(), windowShownAtMs = null)
        assertEquals(carried, after)
    }

    @Test
    fun `opening a screen starts a round trip that applies once it closes`() {
        val editor = editor(packageName = BROWSER, hostViewId = 7)
        val opened = CarriedContexts().afterScreenOpened(githubContext, editor)
        assertEquals(githubRoundTrip(endedAtMs = null), opened.roundTrip)
        assertEquals(ContextResolution.SiteUnknown, resolveReturn(returningEditor(), carried = opened))
        val closed = opened.afterScreenClosed(ENDED_AT)
        assertEquals(returned, resolveReturn(returningEditor(), carried = closed))
    }

    @Test
    fun `opening a screen for another app or no context drops the round trip`() {
        val carried = CarriedContexts(roundTrip = githubRoundTrip())
        assertNull(carried.afterScreenOpened(context = null, editor = editor(packageName = BROWSER)).roundTrip)
        assertNull(carried.afterScreenOpened(githubContext, editor = editor(packageName = APP)).roundTrip)
        assertNull(carried.afterScreenOpened(githubContext, editor = null).roundTrip)
    }

    @Test
    fun `the last screen to close sets the end`() {
        val opened = CarriedContexts(roundTrip = githubRoundTrip(endedAtMs = null))
        val closed = opened
            .afterScreenClosed(ENDED_AT)
            .afterScreenClosed(ENDED_AT + 10_000L)
        assertEquals(ENDED_AT + 10_000L, closed.roundTrip?.endedAtMs)
        assertEquals(CarriedContexts(), CarriedContexts().afterScreenClosed(ENDED_AT))
    }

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

    /** The context of the github.com field, as autofill told it. */
    private val githubContext = context(
        packageName = BROWSER,
        webDomain = "github.com",
        source = ContextSource.Fresh,
        isBrowser = true,
    )

    /** The context of the github.com field, as it comes back from Keyguard's screen. */
    private val returned = ContextResolution.Resolved(
        githubContext.copy(source = ContextSource.Sticky),
    )

    /** The github.com field that opened Keyguard's screen, which went away at [endedAtMs]. */
    private fun githubRoundTrip(
        hostViewId: Int? = 7,
        endedAtMs: Long? = ENDED_AT,
    ) = RoundTripContext(
        context = githubContext,
        hostViewId = hostViewId,
        endedAtMs = endedAtMs,
    )

    /** A browser field the user focuses after Keyguard's screen went away. */
    private fun returningEditor(
        startedAtMs: Long = ENDED_AT,
        shownAtMs: Long? = null,
        hostViewId: Int? = 7,
        packageName: String = BROWSER,
    ) = editor(
        packageName = packageName,
        startedAtMs = startedAtMs,
        shownAtMs = shownAtMs,
        hostViewId = hostViewId,
    )

    /** Resolves the [editor] past every timing window of its own fill requests. */
    private fun resolveReturn(
        editor: AutofillKeyboardEditor,
        vararg entries: FillContextEntry,
        carried: CarriedContexts = CarriedContexts(roundTrip = githubRoundTrip()),
        windowShownAtMs: Long? = null,
    ): ContextResolution = resolveContext(
        editor = editor,
        entries = entries.toList(),
        isBrowser = true,
        nowMs = maxOf(editor.startedAtMs, editor.shownAtMs ?: editor.startedAtMs) + 800L,
        carried = carried,
        windowShownAtMs = windowShownAtMs,
    )

    /** What the first field of a browser page, resolved from its fill request, carries over. */
    private fun browserSticky(
        windowShownAtMs: Long,
        hostViewId: Int? = 7,
    ): CarriedContexts {
        val editor = editor(packageName = BROWSER, hostViewId = hostViewId)
        val resolution = resolveContext(
            editor = editor,
            entries = listOf(entry(STARTED_AT + 20L, applicationId = BROWSER, webDomain = "github.com")),
            isBrowser = true,
            nowMs = STARTED_AT + 30L,
            windowShownAtMs = windowShownAtMs,
        )
        assertEquals(fresh("github.com", packageName = BROWSER, isBrowser = true), resolution)
        return CarriedContexts().afterResolved(resolution, editor, windowShownAtMs)
    }

    /** A later field, past every timing window, that gets no fill request of its own. */
    private fun nextBrowserField(
        packageName: String = BROWSER,
        hostViewId: Int? = 7,
    ) = editor(
        packageName = packageName,
        startedAtMs = STARTED_AT + 5_000L,
        hostViewId = hostViewId,
    )

    private fun resolveNextBrowserField(
        carried: CarriedContexts,
        windowShownAtMs: Long?,
        packageName: String = BROWSER,
        hostViewId: Int? = 7,
    ): ContextResolution {
        val editor = nextBrowserField(packageName, hostViewId)
        return resolveContext(
            editor = editor,
            entries = listOf(entry(STARTED_AT + 20L, applicationId = BROWSER, webDomain = "github.com")),
            isBrowser = true,
            nowMs = editor.startedAtMs + 800L,
            carried = carried,
            windowShownAtMs = windowShownAtMs,
        )
    }
}
