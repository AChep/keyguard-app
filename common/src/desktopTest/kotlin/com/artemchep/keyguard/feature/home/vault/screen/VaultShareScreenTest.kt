@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.use
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.browser.PhoneLogin
import com.artemchep.keyguard.common.service.browser.PhoneReview
import com.artemchep.keyguard.common.service.browser.PhoneShareState
import com.artemchep.keyguard.common.service.browser.PhoneStage
import com.artemchep.keyguard.common.service.browser.ShareUnlock
import com.artemchep.keyguard.common.service.browser.WebAvatar
import com.artemchep.keyguard.common.service.browser.WebReceipt
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationEntryImpl
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.NavigationStack
import com.artemchep.keyguard.feature.qr.VaultQrCapabilities
import com.artemchep.keyguard.feature.qr.VaultQrLayout
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.SharedItem
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.ui.theme.plainDarkColorScheme
import com.artemchep.keyguard.ui.theme.plainLightColorScheme
import com.artemchep.keyguard.ui.wizard.WizardPreview
import com.artemchep.keyguard.ui.writeReportPng
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Render synthetic prompts with the real controls and inspect their accessibility actions. */
class LayoutVaultShareScreenTest {
    @Test
    fun countdownSpacingAndOpaqueActionBarSurviveLargeTextAndDarkMode() {
        SwingUtilities.invokeAndWait {
            for (large in listOf(false, true)) {
                scene(large = large) {
                    WebShareContent(WebView(WebStage.REVIEW, connected = true), false, {}, {}) { 157 }
                }.use { scene ->
                    scene.frame()
                    val timer = scene.find("2:37 remaining")
                    val line = scene.nodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
                    // Measure the rendered gap. The progress indicator expands its accessibility
                    // bounds and the timer text is inset inside a rounded pill.
                    scene.render(time).use { image ->
                        val pixels = image.toComposeImageBitmap().toPixelMap()
                        val scheme = if (large) plainDarkColorScheme() else plainLightColorScheme()
                        assertEquals(scheme.surfaceContainer, pixels[2, pixels.height - 2])
                        val x = timer.boundsInRoot.center.x.toInt()
                        val fromLine = line.boundsInRoot.center.y.toInt() downTo timer.boundsInRoot.center.y.toInt()
                        val gap = fromLine.dropWhile { pixels[x, it] != pixels[0, it] }
                            .takeWhile { pixels[x, it] == pixels[0, it] }
                        assertTrue(gap.isNotEmpty(), "The timer touches the line")
                    }
                }
            }
        }
    }

    @Test
    fun loadingIsCenteredAndOnlyAReceiptOffersAutomaticDismissal() {
        SwingUtilities.invokeAndWait {
            val view = mutableStateOf(WebView(WebStage.LOADING))
            val intents = mutableListOf<NavigationIntent>()
            scene {
                NavigationController(canPop = flowOf(true), handle = {
                    intents.add(it)
                    null
                }) {
                    WebShareContent(view.value, false, {}, {})
                }
            }.use { scene ->
                scene.frame("web-loading")
                assertFalse(scene.has("Loading…"))
                val loading = scene.nodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
                assertTrue(loading.boundsInRoot.center.y in 330f..500f)
                assertEquals(195f, loading.boundsInRoot.center.x, 1f)
                for (stage in listOf(WebStage.FAILED, WebStage.UNCERTAIN, WebStage.CANCELED)) {
                    view.value = WebView(stage)
                    scene.frame(stage.name)
                    scene.find("Done")
                    assertFalse(scene.has("Closing in 0:10"))
                }
                view.value = WebView(WebStage.RECEIVED, receipt = WebReceipt(1, 0, 384))
                scene.frame("web-receipt")
                scene.find("1 field · 0 attachments")
                scene.find("Data sent · 384 B")
                scene.find("Closing in 0:10")
                scene.click("Done")
                scene.click("Done")
                assertEquals(listOf<NavigationIntent>(NavigationIntent.PopById("share", exclusive = false)), intents)
            }
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun receiptClosesOnceAtTenSecondsAndCancelsOnExit() = runTest {
        val ticks = mutableListOf<Int>()
        var closed = 0
        val early = launch { countDownWebReceipt(ticks::add) { closed++ } }
        advanceTimeBy(5_000)
        early.cancel()
        ticks.clear()
        launch { countDownWebReceipt(ticks::add) { closed++ } }
        advanceTimeBy(10_000)
        assertEquals(0, closed)
        assertEquals((10 downTo 1).toList(), ticks)
        runCurrent()
        assertEquals(1, closed)
    }

    @Test
    fun vaultScanExplainsTheConnectionAndRequiresContinue() {
        SwingUtilities.invokeAndWait {
            for (web in listOf(true, false)) {
                var attempts = 0
                scene(height = 1400) {
                    if (web) {
                        WebShareContent(WebView(WebStage.SCAN), false, { attempts++ }, {}, scanned = true)
                    } else {
                        PhoneShareContent(PhoneShareState(), false, { attempts++ }, {}, scanned = true)
                    }
                }.use { scene ->
                    scene.frame()
                    assertEquals(0, attempts)
                    assertFalse(scene.has("Scan QR code"))
                    if (web) {
                        scene.find("End-to-end encrypted")
                        scene.find("Check the address")
                        assertFalse(scene.has("Never scan a QR code sent to you."))
                    } else {
                        scene.find("End-to-end encrypted")
                        scene.find("Check the QR code")
                        scene.find("Type the six digits into the extension, then confirm on your phone.")
                        scene.find(
                            "The Keyguard relay can’t read your login. " +
                                "The browser can keep your password after access ends.",
                        )
                        assertFalse(scene.has("Open the Keyguard extension"))
                    }
                    scene.click("Continue")
                    assertEquals(1, attempts)
                }
            }
        }
    }

    @Test
    fun verificationAndTransferStatesFitCompactAndLargeTextScreens() {
        SwingUtilities.invokeAndWait {
            for (large in listOf(false, true)) {
                val code = "025816"
                val cases = listOf(
                    WebView(WebStage.SCAN) to "Scan QR code",
                    WebView(WebStage.CODE, code) to "Cancel",
                    WebView(WebStage.CONFIRM, code) to "Yes, continue",
                    WebView(WebStage.UNLOCK, "Payroll") to "Unlock",
                    WebView(WebStage.REVIEW, work.label, rows, item = work, connected = true, back = {}) to "Send once",
                    WebView(WebStage.SENDING, progress = 43) to "Sending · 43%",
                    WebView(WebStage.SENDING, progress = 100) to "Waiting for receipt…",
                    WebView(WebStage.UNCERTAIN) to "Delivery unconfirmed",
                    WebView(WebStage.RECEIVED, receipt = WebReceipt(2, 1, 2048)) to "Received by browser",
                )
                cases.forEach { (view, title) ->
                    scene(large = large) { WebShareContent(view, false, {}, {}) { 157 } }.use { scene ->
                        scene.frame(view.stage.name + view.progress + if (large) "-rtl" else "")
                        val node = scene.find(title)
                        assertTrue(node.boundsInRoot.width > 0 && node.boundsInRoot.height > 0, title)
                        if (view.stage == WebStage.REVIEW) {
                            val header = scene.find("Payroll")
                            assertFalse(SemanticsProperties.Disabled in header.config)
                            assertFalse(SemanticsActions.OnClick in header.config)
                            assertFalse(SemanticsProperties.LiveRegion in header.config)
                            if (large) return@use
                            val field = scene.find("Username")
                            assertFalse(SemanticsProperties.Disabled in field.config)
                            assertFalse(SemanticsActions.OnClick in field.config)
                        }
                        if (view.stage == WebStage.CODE || view.stage == WebStage.CONFIRM) {
                            assertEquals(view.stage == WebStage.CONFIRM, scene.has("Yes, continue"))
                            assertTrue(
                                scene.nodes().any {
                                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("0 2 5 8 1 6")
                                },
                            )
                        }
                        if (view.stage == WebStage.SENDING) assertFalse(scene.has("Received by browser"))
                    }
                }
            }
        }
    }

    @Test
    fun itemFirstIntroductionExplainsReviewWithoutAskingToPickAgain() {
        SwingUtilities.invokeAndWait {
            val view = WebView(WebStage.SCAN, work.label, item = work, itemFirst = true, back = {})
            scene(height = 1200) { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame("web-item-intro")
                scene.find(work.label)
                scene.find("Open the receiving page")
                scene.find("Verify the connection")
                scene.find("Review your selection and tap Send once.")
                assertFalse(scene.has("Never scan a QR code sent to you."))
                scene.find("Scan QR code")
            }
        }
    }

    @Test
    fun addressStaysWithTheSendButtonEvenForLongSelections() {
        val view = WebView(WebStage.REVIEW, work.label, List(512) { rows.first() }, item = work, connected = true)
        SwingUtilities.invokeAndWait {
            for ((width, height) in listOf(390 to 844, 360 to 640, 640 to 360)) {
                for (scale in listOf(1f, 1.5f, 2f)) {
                    scene(width = width, height = height, scale = scale) {
                        WebShareContent(view, false, {}, {}) { 100 }
                    }.use { scene ->
                        scene.frame("review-$width-$scale")
                        val warning = scene.find("Check that the address bar shows \u2066keyguard.dev/receive/\u2069.")
                        val send = scene.find("Send once")
                        assertTrue(warning.boundsInRoot.height > 0 && warning.boundsInRoot.top >= 0)
                        assertTrue(warning.boundsInRoot.bottom <= send.boundsInRoot.top)
                        assertTrue(send.boundsInRoot.height > 0 && send.boundsInRoot.bottom <= height)
                        val list = scene.nodes().single { SemanticsActions.ScrollToIndex in it.config }
                        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(10))
                        scene.frame("review-$width-$scale-scrolled")
                        val visible = scene.nodes().filter { it.contains("Username") }
                        assertTrue(
                            visible.any {
                                it.boundsInRoot.height >= 40 && it.boundsInRoot.bottom <= warning.boundsInRoot.top
                            },
                        )
                    }
                }
            }
        }
    }

    @Test
    fun largeSelectionWarningsLeaveSpaceToChangeTheSelection() {
        val limits = WebLimits.local.copy(fields = 1, fileBytes = 1024)
        SwingUtilities.invokeAndWait {
            for (indices in listOf(setOf(0, 1), setOf(0, 1, 2))) {
                val view = WebView(
                    WebStage.SELECT,
                    work.label,
                    rows,
                    item = work,
                    selected = indices,
                    summary = { WebSelection(it, limits) },
                )
                scene(width = 640, height = 360, scale = 2f) {
                    WebShareContent(view, false, {}, {})
                }.use { scene ->
                    scene.frame()
                    val list = scene.nodes().single { SemanticsActions.ScrollToIndex in it.config }
                    assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(4))
                    scene.frame("selection-compact-${indices.size}")
                    val field = scene.find("Username").boundsInRoot
                    assertTrue(field.height >= 40)
                    assertTrue(field.bottom <= scene.find("Review selection").boundsInRoot.top)
                }
            }
        }
    }

    @Test
    fun scannerGuideAdaptsWithoutAddingModeButtons() {
        SwingUtilities.invokeAndWait {
            for (width in listOf(320, 360, 600, 840)) {
                scene(width = width, height = if (width > 600) 410 else 800, large = width == 320) {
                    VaultQrLayout(VaultQrCapabilities(webSharing = true, passkeys = true), true) {
                        Box(Modifier.aspectRatio(1f).testTag("camera"))
                    }
                }.use { scene ->
                    scene.frame("qr-$width")
                    val camera = scene.nodes()
                        .single { it.config.getOrNull(SemanticsProperties.TestTag) == "camera" }
                        .boundsInRoot
                    val guide = scene.find("What you can scan").boundsInRoot
                    // Clipped bounds: they are empty for what the window cuts off.
                    assertTrue(camera.width > 0 && camera.height > 0, "The camera at $width: $camera")
                    assertTrue(guide.width > 0 && guide.height > 0, "The guide at $width: $guide")
                    assertFalse(camera.overlaps(guide), "The guide $guide at $width covers the camera $camera")
                    for (card in listOf(
                        "Passkeys",
                        "Share with a browser",
                        "Send to web",
                        "Link a device",
                        "Add authenticator key",
                        "Google Authenticator",
                    )) {
                        val node = scene.find(card)
                        assertFalse(SemanticsActions.OnClick in node.config)
                        assertFalse(SemanticsProperties.Disabled in node.config)
                    }
                }
            }
        }
    }
}

class VaultShareScreenTest {
    @Test
    fun groupedContentKeepsOriginalIndicesAndRequiresAnExplicitSelection() {
        SwingUtilities.invokeAndWait {
            var submitted: List<Int>? = null
            val view = WebView(WebStage.SELECT, "Payroll", rows) { _, selected -> submitted = selected }
            scene { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame()
                assertNotNull(scene.find("Review selection").config.getOrNull(SemanticsProperties.Disabled))
                scene.click("report.pdf")
                scene.frame("selection")
                scene.click("Review selection")
                assertEquals(listOf(1), submitted)
            }
        }
    }

    @Test
    fun countAndLimitLabelsUseIndependentPluralsAndTheNegotiatedLimits() {
        SwingUtilities.invokeAndWait {
            val limits = WebLimits.local.copy(fields = 1, files = 2, fileBytes = 1024)
            val view = WebView(WebStage.SELECT, "Payroll", rows, summary = { WebSelection(it, limits) })
            scene(height = 1400) { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.find(
                    "Up to 1 field and 2 attachments per transfer (1.0 KiB total). " +
                        "Only synced attachments can be sent.",
                )
                scene.click("Username")
                scene.frame()
                scene.find("1 field · 0 attachments")
                scene.click("report.pdf")
                scene.frame()
                scene.find("Files may exceed 1.0 KiB. Keyguard checks the actual size before sending.")
                assertFalse(SemanticsProperties.Disabled in scene.find("Review selection").config)
                scene.click("Password")
                scene.frame()
                assertTrue(SemanticsProperties.Disabled in scene.find("Review selection").config)
            }
        }
    }

    @Test
    fun searchPreservesTheOriginalIndexOfDuplicateNames() {
        SwingUtilities.invokeAndWait {
            val items = listOf(WebRow(work.label, "Personal", type = DSecret.Type.Login), work)
            var picked: List<Int>? = null
            val view = WebView(WebStage.PICK, rows = items) { _, indices -> picked = indices }
            scene { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.enter("nothing")
                scene.frame("search-empty")
                scene.find("No matches")
                scene.enter("work")
                scene.frame()
                scene.click("Payroll")
                assertEquals(listOf(1), picked)
            }
        }
    }

    @Test
    fun backKeepsSearchAndClockTicksKeepTheSelection() {
        SwingUtilities.invokeAndWait {
            val items = listOf(WebRow(work.label, "Personal", type = DSecret.Type.Login), work)
            val picker = WebView(WebStage.PICK, rows = items, connected = true)
            val view = mutableStateOf(picker)
            val seconds = mutableIntStateOf(170)
            var backs = 0
            val choose = WebView(
                WebStage.SELECT,
                "Payroll",
                rows,
                item = items.last(),
                connected = true,
                selected = setOf(1),
                back = {
                    backs++
                    view.value = picker
                },
            )
            scene {
                WebShareContent(view.value, false, {}, {}) { seconds.intValue }
            }.use { scene ->
                scene.frame("web-picker")
                scene.find("Step 1 of 3")
                scene.enter("Work")
                scene.frame()
                assertFalse(scene.has("Personal"))
                view.value = choose
                scene.frame()
                scene.find("Step 2 of 3")
                scene.find("0 fields · 1 attachment\nEstimated file size · 512.0 KiB")
                scene.click("Username")
                seconds.intValue--
                scene.frame("web-edit")
                scene.find("1 field · 1 attachment\nEstimated file size · 512.0 KiB")
                scene.find("2:49 remaining")
                val back = scene.nodes().first {
                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Back") &&
                        SemanticsActions.OnClick in it.config
                }
                assertTrue(back.config[SemanticsActions.OnClick].action!!.invoke())
                scene.frame()
                assertEquals(1, backs)
                scene.find("Work")
                assertFalse(scene.has("Personal"))
            }
        }
    }

    @Test
    fun systemBackReturnsToThePickerAndConfirmsBeforeDisconnecting() {
        SwingUtilities.invokeAndWait {
            val scope = MainScope()
            val entry = NavigationEntryImpl("test", scope, "web", VaultRoute())
            val picker = WebView(WebStage.PICK, connected = true)
            val view = mutableStateOf(picker)
            view.value = WebView(WebStage.SELECT, connected = true, back = { view.value = picker })
            var stops = 0
            try {
                scene {
                    CompositionLocalProvider(LocalNavigationEntry provides entry) {
                        WebShareNavigation(view.value, { stops++ }) {}
                    }
                }.use { scene ->
                    scene.frame()
                    entry.activeBackPressInterceptorsStateFlow.value.values.single().block()
                    scene.frame()
                    assertEquals(picker, view.value)
                    assertFalse(scene.has("End transfer?"))
                    entry.activeBackPressInterceptorsStateFlow.value.values.single().block()
                    scene.frame()
                    scene.find("End transfer?")
                    assertEquals(0, stops)
                    scene.click("End transfer")
                    assertEquals(1, stops)
                }
                assertTrue(entry.activeBackPressInterceptorsStateFlow.value.isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun itemShortcutConnectsBeforeReview() {
        SwingUtilities.invokeAndWait {
            val view = WebView(WebStage.SELECT, work.label, rows, item = work, itemFirst = true)
            scene { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame("web-before-scan")
                scene.find("Step 1 of 2")
                scene.find("Connect browser")
                assertFalse(scene.has("Review selection"))
            }
        }
    }

    @Test
    fun expiredPromptDismissesOnlyItsOwnAccessDialog() {
        SwingUtilities.invokeAndWait {
            val pending = mutableStateOf<ShareUnlock?>(ShareUnlock())
            val shown = mutableStateOf<NavigationIntent.NavigateToRoute?>(null)
            val intents = mutableListOf<NavigationIntent>()
            scene {
                val base = LocalNavigationRouter.current
                val scope = rememberCoroutineScope()
                val stack = shown.value?.let { intent ->
                    val dialog = remember(intent) { NavigationEntryImpl("test", scope, "auth", intent.route) }
                    NavigationStack(base.id, base.value.add(dialog))
                } ?: base
                NavigationController(canPop = flowOf(true), handle = {
                    intents.add(it)
                    null
                }) {
                    CompositionLocalProvider(LocalNavigationRouter provides stack) {
                        ShareUnlockEffect(pending.value)
                    }
                }
            }.use { scene ->
                scene.frame()
                shown.value = intents.single() as NavigationIntent.NavigateToRoute
                scene.frame()
                assertEquals(1, intents.size)
                pending.value = null
                scene.frame()
                assertEquals(2, intents.size)
                assertEquals(NavigationIntent.PopById("auth", exclusive = false), intents.last())
            }
        }
    }

    @Test
    fun itemUnlockCannotAuthorizeSending() {
        SwingUtilities.invokeAndWait {
            val view = mutableStateOf(WebView(WebStage.UNLOCK, "Payroll"))
            scene { WebShareContent(view.value, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.find("Unlock")
                assertFalse(scene.nodes().any { SemanticsActions.SetText in it.config })
                var submitted: String? = null
                view.value = WebView(WebStage.REVIEW, "Payroll", rows) { text, _ -> submitted = text }
                scene.frame()
                assertFalse(scene.nodes().any { SemanticsProperties.Password in it.config })
                assertEquals(null, submitted)
                assertFalse(SemanticsProperties.Disabled in scene.find("Send once").config)
                scene.click("Send once")
                assertEquals("", submitted)
            }
        }
    }

    @Test
    fun onlyPromotedTransfersCanHideWithoutCanceling() {
        SwingUtilities.invokeAndWait {
            val view = mutableStateOf(WebView(WebStage.LOADING))
            val background = mutableStateOf(true)
            val intents = mutableListOf<NavigationIntent>()
            val hide = "Continue in background"
            val keepOpen = "Keep this screen open until the transfer finishes."
            scene {
                NavigationController(
                    canPop = flowOf(true),
                    handle = {
                        intents.add(it)
                        null
                    },
                ) {
                    WebShareContent(view.value, background.value, {}, { error("Unexpected cancel") })
                }
            }.use { scene ->
                scene.frame()
                assertFalse(scene.has(hide))
                view.value = WebView(WebStage.PREPARING)
                scene.frame()
                scene.find(hide)
                view.value = WebView(WebStage.SENDING, progress = 42)
                background.value = false
                scene.frame()
                scene.find(keepOpen)
                assertFalse(scene.has(hide))
                background.value = true
                scene.frame("web-background")
                assertFalse(scene.has(keepOpen))
                scene.click(hide)
                assertEquals(NavigationIntent.Pop, intents.single())
                view.value = WebView(WebStage.RECEIVED, receipt = WebReceipt(2, 1, 2048))
                scene.frame()
                assertFalse(scene.has(hide))
            }
        }
    }

    @Test
    fun stoppingBeforeOrAfterReleaseDoesNotResubmitOrReportSuccess() {
        SwingUtilities.invokeAndWait {
            for (released in listOf(false, true)) {
                val state = mutableStateOf(
                    if (released) WebView(WebStage.SENDING, progress = 100) else WebView(WebStage.PREPARING),
                )
                var stops = 0
                scene {
                    WebShareContent(
                        state.value,
                        true,
                        { error("Scanning cannot restart") },
                        cancel = {
                            stops++
                            val result = if (released) WebStage.UNCERTAIN else WebStage.CANCELED
                            state.value = WebView(result)
                        },
                    )
                }.use { scene ->
                    scene.frame()
                    scene.click("Cancel")
                    scene.frame()
                    assertEquals(1, stops)
                    scene.find(if (released) "Delivery unconfirmed" else "Transfer canceled")
                    scene.find("Done")
                    assertFalse(scene.has("Received by browser"))
                    assertFalse(scene.has("Send once"))
                }
            }
        }
    }
}

private val work = WebRow(
    "Payroll",
    "Work",
    type = DSecret.Type.Login,
    avatar = WebAvatar(
        VaultItemIcon.TextIcon("Pa"),
        ArgbColor(0xff5462c2.toInt()),
        ArgbColor(0xff98b5ff.toInt()),
        true,
        false,
    ),
)
private val rows = listOf(
    WebRow("Username", "alice"),
    WebRow("report.pdf", "", 524_288),
    WebRow("Password", "••••••"),
)

class PhoneFillVaultShareScreenTest {
    @Test
    fun browserGuideAndRequestHaveAnOpaqueFooterInBothThemes() {
        SwingUtilities.invokeAndWait {
            for (large in listOf(false, true)) {
                val state = mutableStateOf(PhoneShareState())
                scene(large = large) { PhoneShareContent(state.value, false, {}, {}) }.use { scene ->
                    scene.frame(if (large) "browser-intro-rtl" else "browser-intro")
                    scene.find("Open the Keyguard extension")
                    scene.find("On a computer you trust, choose “Use phone”, then “Show QR code” if prompted.")
                    scene.find("Verify the connection")
                    scene.find("Fill from phone")
                    scene.find("Only scan a code from the Keyguard extension. Never use one from a website or message.")
                    scene.find("Scan QR code")
                    scene.assertShareBar(large)
                    state.value = phoneReview()
                    scene.frame()
                    scene.assertShareBar(large)
                    scene.find("0:56 remaining")
                    scene.find("Deny")
                    scene.find("Fill once")
                }
            }
        }
    }

    @Test
    fun browserStatusIsCenteredAndOnlyEndsOnAnExplicitAction() {
        SwingUtilities.invokeAndWait {
            val stages = mapOf(
                PhoneStage.CONNECTING to "Connecting…",
                PhoneStage.READY to "Ready for requests",
                PhoneStage.EMPTY to "No matching logins",
                PhoneStage.ENDED to "Access ended",
                PhoneStage.FAILED to "Could not complete the request",
            )
            for ((stage, title) in stages) {
                val ready = stage == PhoneStage.READY
                val active = ready || stage == PhoneStage.CONNECTING
                scene { PhoneShareContent(PhoneShareState(stage, seconds = 56), true, {}, {}) }.use { scene ->
                    scene.frame("browser-" + stage.name.lowercase())
                    scene.assertShareBar(false)
                    assertTrue(scene.find(title).boundsInRoot.center.y in 280f..540f)
                    assertEquals(ready, scene.has("0:56 remaining"))
                    scene.find(if (active) "End access" else "Done")
                    assertFalse(scene.has("Closing in 0:10"))
                }
            }
        }
    }

    @Test
    fun compactRequestKeepsBothActionsVisibleAndTheGuidanceInTheList() {
        SwingUtilities.invokeAndWait {
            scene(width = 640, height = 360) { PhoneShareContent(phoneReview(), false, {}, {}) }.use { scene ->
                scene.frame("request-compact")
                val address = scene.find("https://payroll.accounts.example.com:8443")
                assertTrue(scene.find("0:56 remaining").boundsInRoot.bottom <= address.boundsInRoot.top)
                assertTrue(scene.find("Deny").boundsInRoot.top > address.boundsInRoot.top)
                assertTrue(scene.find("Fill once").boundsInRoot.bottom <= 360f)
            }
        }
    }

    private fun ImageComposeScene.assertShareBar(large: Boolean) {
        render(time).use { image ->
            val pixels = image.toComposeImageBitmap().toPixelMap()
            val scheme = if (large) plainDarkColorScheme() else plainLightColorScheme()
            assertEquals(scheme.surfaceContainer, pixels[2, pixels.height - 2])
        }
    }

    @Test
    fun scrollingKeepsConsentVisibleAndResizingKeepsTheSelection() {
        SwingUtilities.invokeAndWait {
            val state = phoneReview()
            scene { PhoneShareContent(state, false, {}, {}) }.use { scene ->
                scene.frame()
                val timer = scene.find("0:56 remaining").boundsInRoot
                val warning = "Check the address in the browser’s address bar. " +
                    "Your phone can’t verify the address reported by the extension."
                scene.click("Payroll · alice")
                scene.frame()
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                scene.scrollToRetentionNote(compact = false)
                scene.frame("browser-review-scrolled")
                assertFalse(scene.has("URL"))
                assertEquals(timer, scene.find("0:56 remaining").boundsInRoot)
                val note = scene.find(warning).boundsInRoot
                assertTrue(note.height > 0 && note.bottom <= scene.find("1 login selected").boundsInRoot.top)
                assertFalse(scene.nodes().any { SemanticsActions.SetText in it.config })
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.constraints = Constraints(maxWidth = 390, maxHeight = 360)
                scene.frame()
                scene.scrollToRetentionNote(compact = true)
                scene.frame("browser-review-short")
                val retention = scene.find("The browser can keep your password after access ends.")
                assertTrue(retention.boundsInRoot.height > 0)
                assertTrue(retention.boundsInRoot.bottom <= scene.find("Deny").boundsInRoot.top)
                val approve = scene.find("Approve and fill")
                assertTrue(approve.boundsInRoot.bottom <= 360f)
                assertFalse(SemanticsProperties.Disabled in approve.config)
            }
        }
    }

    private fun ImageComposeScene.scrollToRetentionNote(compact: Boolean) {
        val list = nodes().single { SemanticsActions.ScrollToIndex in it.config }
        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(if (compact) 10 else 9))
    }

    @Test
    fun checkingShowsOnlyTheProgressIndicatorAndKeepsTheExitAction() {
        SwingUtilities.invokeAndWait {
            var ended = false
            scene {
                PhoneShareContent(PhoneShareState(PhoneStage.CHECKING), false, {}, { ended = true })
            }.use { scene ->
                scene.frame("phone-checking")
                assertFalse(scene.has("Loading…"))
                scene.nodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
                scene.click("End access")
                assertTrue(ended)
            }
        }
    }

    @Test
    fun fillRequestShowsTheEntireAddressLeftToRightBeforeChoosingALogin() {
        SwingUtilities.invokeAndWait {
            val state = phoneReview()
            val address = checkNotNull(state.review).origin
            for (large in listOf(false, true)) {
                scene(large = large) { PhoneShareContent(state, true, {}, {}) }.use { scene ->
                    scene.frame(if (large) "request-rtl" else "request")
                    val node = scene.find(address)
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                    val layout = layouts.single { it.layoutInput.text.text == address }
                    assertEquals(ResolvedTextDirection.Ltr, layout.getParagraphDirection(0))
                    assertFalse(layout.hasVisualOverflow)
                    assertEquals(address.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
                    assertTrue(SemanticsProperties.Disabled in scene.find("Fill once").config)
                }
            }
        }
    }

    @Test
    fun addressDetailsAndSuggestionWarningAreLocalToTheRequest() {
        SwingUtilities.invokeAndWait {
            val state = mutableStateOf(phoneReview(suggested = true))
            val review = checkNotNull(state.value.review)
            val address = review.url
            val warning = "This item isn’t saved for " + review.origin + "."
            scene(height = 1650) { PhoneShareContent(state.value, true, {}, {}) }.use { scene ->
                scene.frame()
                assertFalse(scene.has(address))
                scene.click("URL")
                scene.frame()
                scene.find(address)
                assertFalse(scene.has(warning))
                scene.click("Mail · alice")
                scene.frame()
                val note = scene.find(warning)
                assertTrue(note.boundsInRoot.top >= scene.find("Mail · alice").boundsInRoot.bottom)
                assertTrue(note.boundsInRoot.bottom <= scene.find("Allow requests for 5 minutes").boundsInRoot.top)
                scene.click("Payroll · alice")
                scene.frame()
                assertFalse(scene.has(warning))
                state.value = phoneReview(suggested = true)
                scene.frame()
                assertFalse(scene.has(address))
            }
        }
    }

    @Test
    fun protectedLoginApprovalHasNoInlinePasswordForOnceAndTimedFills() {
        SwingUtilities.invokeAndWait {
            for (timed in listOf(false, true)) {
                val decisions = mutableListOf<Pair<PhoneLogin?, List<PhoneLogin>>>()
                val state = phoneReview { login, scope -> decisions += login to scope }
                val login = checkNotNull(state.review).logins.first()
                assertTrue(login.reprompt)
                scene(height = 1400) { PhoneShareContent(state, false, {}, {}) }.use { scene ->
                    scene.frame()
                    assertTrue(SemanticsProperties.Disabled in scene.find("Fill once").config)
                    scene.click(login.title)
                    scene.frame()
                    if (timed) {
                        scene.click("Allow requests for 5 minutes")
                        scene.frame()
                    }
                    assertTrue(decisions.isEmpty())
                    assertFalse(scene.nodes().any { SemanticsActions.SetText in it.config })
                    scene.find("The browser can keep your password after access ends.")
                    val button = if (timed) "Approve and fill" else "Fill once"
                    val action = scene.nodes().single {
                        it.contains(button) && SemanticsProperties.Selected !in it.config
                    }
                    assertFalse(SemanticsProperties.Disabled in action.config)
                    assertTrue(action.config[SemanticsActions.OnClick].action!!.invoke())
                    assertEquals(login, decisions.single().first)
                    assertEquals(if (timed) listOf(login) else emptyList(), decisions.single().second)
                }
            }
        }
    }

    @Test
    fun changingScopeOrRequestDoesNotCarryConsentForward() {
        SwingUtilities.invokeAndWait {
            val state = mutableStateOf(phoneReview())
            scene(height = 1400) { PhoneShareContent(state.value, true, {}, {}) }.use { scene ->
                scene.frame()
                scene.find("Deny")
                scene.click("Payroll · alice")
                scene.frame()
                assertTrue(
                    scene.nodes().any {
                        it.contains("Fill once") && it.config.getOrNull(SemanticsProperties.Selected) == true
                    },
                )
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                scene.click("Select all eligible logins in this account")
                scene.frame("scope")
                scene.find("2 logins selected")
                assertFalse(scene.nodes().any { SemanticsActions.SetText in it.config })
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                state.value = state.value.copy(seconds = 42)
                scene.frame()
                scene.find("2 logins selected")
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.click("Select all eligible logins in this account")
                scene.frame()
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.find("1 login selected")
                scene.click("Payroll · bob")
                scene.frame()
                assertFalse(scene.nodes().any { SemanticsProperties.Password in it.config })
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                assertFalse(scene.has("2 logins selected"))
                assertFalse(scene.has("Mail · alice"))
                state.value = phoneReview()
                scene.frame()
                assertFalse(scene.has("Allow requests for 5 minutes"))
                assertFalse(scene.nodes().any { SemanticsProperties.Password in it.config })
            }
        }
    }
}

// Frames are rendered serially on the Swing event thread.
private var time = 0L

private fun ImageComposeScene.frame(name: String? = null) {
    render(time).close()
    render(time + 16_000_000).close()
    time += 1_000_000_000
    render(time).use { image ->
        if (name != null) {
            image.writeReportPng("build/reports/vault-share/$name.png")
        }
    }
}

private fun phoneReview(
    suggested: Boolean = false,
    decide: (PhoneLogin?, List<PhoneLogin>) -> Unit = { _, _ -> },
): PhoneShareState {
    val origin = "https://payroll.accounts.example.com:8443"
    val request = ShareMessage.Fill(1, "$origin/sign-in?work=1#user", listOf("username", "password"))
    val mail = if (suggested) PhoneLogin.Kind.SUGGESTED else PhoneLogin.Kind.SCOPE_ONLY
    val logins = listOf(
        PhoneLogin(SharedItem("a", "1", "1"), "Payroll · alice", "Work", PhoneLogin.Kind.MATCHED, reprompt = true),
        PhoneLogin(SharedItem("a", "2", "1"), "Mail · alice", "Work", mail, reprompt = false),
        PhoneLogin(SharedItem("b", "3", "1"), "Payroll · bob", "Personal", PhoneLogin.Kind.MATCHED, reprompt = false),
    )
    return PhoneShareState(
        PhoneStage.REVIEW,
        seconds = 56,
        review = PhoneReview(request, true, logins, decide),
    )
}

private fun scene(
    large: Boolean = false,
    height: Int = 844,
    width: Int = if (large) 360 else 390,
    scale: Float = if (large) 1.5f else 1f,
    content: @Composable () -> Unit,
): ImageComposeScene {
    val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry.createUnsafe(this)
    }
    owner.lifecycle.currentState = Lifecycle.State.RESUMED
    return ImageComposeScene(
        width = width,
        height = height,
        density = Density(1f, scale),
        layoutDirection = if (large) LayoutDirection.Rtl else LayoutDirection.Ltr,
    ) {
        val scope = rememberCoroutineScope()
        val entry = remember { NavigationEntryImpl("test", scope, "share", VaultRoute()) }
        CompositionLocalProvider(
            LocalLifecycleOwner provides owner,
            LocalNavigationEntry provides entry,
            LocalNavigationRouter provides NavigationStack("vault", persistentListOf(entry)),
        ) {
            WizardPreview(dark = large, content = content)
        }
    }
}

private fun ImageComposeScene.nodes() = semanticsOwners.flatMap { descendants(it.rootSemanticsNode) }

private fun descendants(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descendants)

private fun SemanticsNode.contains(title: String) =
    config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true

private fun ImageComposeScene.has(title: String) = nodes().any { it.contains(title) }

private fun ImageComposeScene.find(title: String) = assertNotNull(nodes().firstOrNull { it.contains(title) }, title)

private fun ImageComposeScene.enter(value: String) {
    val input = nodes().single { SemanticsActions.SetText in it.config }
    assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
}

private fun ImageComposeScene.click(title: String) {
    val node = find(title)
    assertTrue(node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true, title)
}
