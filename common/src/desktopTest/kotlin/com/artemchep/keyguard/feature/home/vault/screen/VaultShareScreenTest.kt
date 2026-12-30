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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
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
import com.artemchep.keyguard.common.service.browser.ReceiveField
import com.artemchep.keyguard.common.service.browser.ReceiveFile
import com.artemchep.keyguard.common.service.browser.ReceiveStage
import com.artemchep.keyguard.common.service.browser.ReceiveState
import com.artemchep.keyguard.common.service.browser.ShareUnlock
import com.artemchep.keyguard.common.service.browser.WebAvatar
import com.artemchep.keyguard.common.service.browser.WebReceipt
import com.artemchep.keyguard.common.service.browser.WebRow
import com.artemchep.keyguard.common.service.browser.WebSelection
import com.artemchep.keyguard.common.service.browser.WebStage
import com.artemchep.keyguard.common.service.browser.WebView
import com.artemchep.keyguard.copy.GetBarcodeImageJvm
import com.artemchep.keyguard.feature.auth.common.LocalMaskOnFocusLoss
import com.artemchep.keyguard.feature.auth.common.VisibilityState
import com.artemchep.keyguard.feature.auth.common.VisibilityToggle
import com.artemchep.keyguard.feature.barcodetype.GetBarcodeImage
import com.artemchep.keyguard.feature.home.vault.VaultRoute
import com.artemchep.keyguard.feature.home.vault.apple.VaultListFixtures
import com.artemchep.keyguard.feature.home.vault.apple.VaultListTestHarness
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.LocalNavigationRouter
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationEntryImpl
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.NavigationStack
import com.artemchep.keyguard.feature.qr.AuthenticatorRow
import com.artemchep.keyguard.feature.qr.AuthenticatorStep
import com.artemchep.keyguard.feature.qr.AuthenticatorView
import com.artemchep.keyguard.feature.qr.ScanAuthenticator
import com.artemchep.keyguard.feature.qr.VaultQrCapabilities
import com.artemchep.keyguard.feature.qr.VaultQrLayout
import com.artemchep.keyguard.feature.qr.scanBarcodeFromXzingBitmap
import com.artemchep.keyguard.feature.sharing.ShareInvite
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.SharedItem
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.web_share_selected_step_text
import com.artemchep.keyguard.res.web_share_send_button
import com.artemchep.keyguard.res.web_share_send_step_text
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.assertWhole
import com.artemchep.keyguard.ui.concealedText
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithDescription
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.textLayout
import com.artemchep.keyguard.ui.textNode
import com.artemchep.keyguard.ui.theme.plainDarkColorScheme
import com.artemchep.keyguard.ui.theme.plainLightColorScheme
import com.artemchep.keyguard.ui.wizard.WizardPreview
import com.artemchep.keyguard.ui.writeReportPng
import com.google.zxing.BinaryBitmap
import com.google.zxing.client.j2se.BufferedImageLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.skia.EncodedImageFormat
import org.koin.compose.KoinContext
import org.koin.core.Koin
import org.koin.dsl.module
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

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
                    val line = scene.mergedNodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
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
                scene.find("Loading…")
                val loading = scene.mergedNodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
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
                scene.find("1 field")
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

    private fun sendStepText(resource: StringResource) = runBlocking {
        val label = getString(Res.string.web_share_send_button)
        val text = getString(resource, label)
        assertTrue(label in text)
        text
    }

    @Test
    fun vaultScanExplainsTheConnectionAndRequiresContinue() {
        val review = sendStepText(Res.string.web_share_send_step_text)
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
                        scene.find("Check the receiving device")
                        scene.find(review)
                        scene.find("Never scan a forwarded code. Scan only from a device you trust.")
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
                    WebView(WebStage.UNLOCK, "Payroll") to "Confirm your identity",
                    WebView(WebStage.REVIEW, work.label, rows, item = work, connected = true, back = {}) to "Send once",
                    WebView(WebStage.SENDING, progress = 43) to "Sending · 43%",
                    WebView(WebStage.SENDING, progress = 100) to "Waiting for receipt…",
                    WebView(WebStage.UNCERTAIN) to "Delivery unconfirmed",
                    WebView(WebStage.RECEIVED, receipt = WebReceipt(2, 1, 2048)) to "Item delivered",
                )
                cases.forEach { (view, title) ->
                    scene(large = large) { WebShareContent(view, false, {}, {}) { 157 } }.use { scene ->
                        scene.frame(view.stage.name + view.progress + if (large) "-rtl" else "")
                        val node = scene.find(title)
                        assertTrue(node.boundsInRoot.width > 0 && node.boundsInRoot.height > 0, title)
                        if (view.stage == WebStage.REVIEW) {
                            assertWhole(scene.textNode("Send to another device"))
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
                                scene.mergedNodes().any {
                                    it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("0 2 5 8 1 6")
                                },
                            )
                        }
                        if (view.stage == WebStage.SENDING) {
                            assertFalse(scene.has("Item delivered"))
                            val expected = if (view.progress == 100) {
                                ProgressBarRangeInfo.Indeterminate
                            } else {
                                ProgressBarRangeInfo(0.43f, 0f..1f)
                            }
                            assertEquals(expected, scene.progress())
                        }
                    }
                }
            }
        }
    }

    @Test
    fun approvalButtonsFitOnOneLineOrStackWithoutTruncation() {
        SwingUtilities.invokeAndWait {
            for ((width, scale) in listOf(390 to 1f, 320 to 2f)) {
                val view = WebView(WebStage.CONFIRM, "025816")
                scene(width = width, scale = scale) { WebShareContent(view, false, {}, {}) }.use { scene ->
                    scene.frame("confirm-$width-$scale")
                    assertWhole(scene.textNode("Verify the connection"))
                    val decline = scene.find("No, cancel")
                    val accept = scene.find("Yes, continue")
                    for (button in listOf(decline, accept)) {
                        val touch = button.touchBoundsInRoot
                        assertTrue(touch.height >= 48f, touch.toString())
                        val label = scene.textNode(button.config[SemanticsProperties.Text].single().text)
                        val layout = label.textLayout()
                        assertWhole(label)
                        assertEquals(1, layout.lineCount)
                        assertEquals(layout.layoutInput.text.length, layout.getLineEnd(0, visibleEnd = true))
                        assertTrue(layout.getLineRight(0) - layout.getLineLeft(0) <= label.boundsInRoot.width + 1f)
                        assertTrue(layout.getLineBottom(0) <= label.boundsInRoot.height + 1f)
                    }
                    val cancel = decline.boundsInRoot
                    val approve = accept.boundsInRoot
                    if (scale == 1f) {
                        assertEquals(cancel.top, approve.top)
                        assertEquals(cancel.bottom, approve.bottom)
                        assertTrue(cancel.right < approve.left)
                    } else {
                        assertTrue(cancel.bottom < approve.top)
                        assertEquals(cancel.width, approve.width)
                    }
                }
            }
        }
    }

    @Test
    fun itemFirstIntroductionExplainsReviewWithoutAskingToPickAgain() {
        val review = sendStepText(Res.string.web_share_selected_step_text)
        SwingUtilities.invokeAndWait {
            val view = WebView(WebStage.SCAN, work.label, item = work, itemFirst = true, back = {})
            scene(height = 1200) { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame("web-item-intro")
                scene.find(work.label)
                scene.find("Send a one-time copy")
                scene.find("Show a QR code on the other device")
                scene.find(
                    "In Keyguard, choose Vault → More → Receive from another device. " +
                        "In a browser, open \u2066keyguard.dev/receive/\u2069.",
                )
                scene.find("Verify the connection")
                scene.find(review)
                scene.find("Never scan a forwarded code. Scan only from a device you trust.")
                scene.find("Scan QR code")
            }
        }
    }

    @Test
    fun destinationCheckStaysWithTheSendButtonEvenForLongSelections() {
        val view = WebView(WebStage.REVIEW, work.label, List(512) { rows.first() }, item = work, connected = true)
        SwingUtilities.invokeAndWait {
            for ((width, height) in listOf(390 to 844, 360 to 640, 640 to 360)) {
                for (scale in listOf(1f, 1.5f, 2f)) {
                    scene(width = width, height = height, scale = scale) {
                        WebShareContent(view, false, {}, {}) { 100 }
                    }.use { scene ->
                        scene.frame("review-$width-$scale")
                        val warning = scene.find(DESTINATION_CHECK)
                        val send = scene.find("Send once")
                        assertTrue(warning.boundsInRoot.height > 0 && warning.boundsInRoot.top >= 0)
                        assertTrue(warning.boundsInRoot.bottom <= send.boundsInRoot.top)
                        assertTrue(send.boundsInRoot.height > 0 && send.boundsInRoot.bottom <= height)
                        val list = scene.mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
                        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(10))
                        scene.frame("review-$width-$scale-scrolled")
                        val visible = scene.mergedNodes().filter { it.contains("Username") }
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
                    val list = scene.mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
                    assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(3))
                    scene.frame("selection-compact-${indices.size}")
                    if (indices.size == 3) {
                        val note = scene.find("Select up to 1 field.").boundsInRoot
                        assertTrue(note.bottom <= scene.find("Review selection").boundsInRoot.top)
                    }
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
                    val camera = scene.mergedNodes()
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
                        "Send to another device",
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

class CompactVaultShareScreenTest {
    @Test
    fun smallWindowsKeepConsentAndTheDestinationCheckTogetherAfterTheFields() {
        SwingUtilities.invokeAndWait {
            var submissions = 0
            val view = WebView(WebStage.REVIEW, work.label, rows, item = work, connected = true, back = {}) { _, _ ->
                submissions++
            }
            scene(width = 360, height = 320, scale = 2f) {
                WebShareContent(view, false, {}, {}) { 100 }
            }.use { scene ->
                scene.frame("review-tiny")
                val list = scene.mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
                val scroll = list.config[SemanticsActions.ScrollBy].action!!

                // Scroll by part of a page, as a reader would, without depending on row indices.
                fun scrollTo(
                    label: String,
                    linesHeight: Float = Float.MAX_VALUE,
                ) {
                    repeat(20) {
                        val node = scene.nodeWithTextOrNull(label)
                        if (node != null && node.boundsInRoot.height >= minOf(linesHeight, node.size.height - 1f)) {
                            return
                        }
                        assertTrue(scroll(0f, 96f))
                        scene.frame()
                        scene.frame()
                    }
                    fail("Could not scroll to $label")
                }
                scrollTo("Username")
                scene.frame("review-tiny-field")
                assertFalse(scene.has("Send once"))
                // At double text size the warning can be taller than the available space.
                // Its beginning must clear the toolbar, and its end must stay beside approval.
                scrollTo(DESTINATION_CHECK, linesHeight = 120f)
                scene.frame("review-tiny-warning")
                val title = scene.textNode("Review selection")
                assertTrue(scene.find(DESTINATION_CHECK).boundsInRoot.top >= title.boundsInRoot.bottom)
                scrollTo("Send once")
                scene.frame("review-tiny-actions")
                val send = scene.find("Send once")
                val check = scene.find(DESTINATION_CHECK).boundsInRoot
                assertTrue(check.height > 0 && check.bottom <= send.boundsInRoot.top)
                assertTrue(send.boundsInRoot.bottom <= 320)
                assertEquals(send.size.height.toFloat(), send.boundsInRoot.height, 1f)
                assertEquals(0, submissions)
                scene.click("Send once")
                assertEquals(1, submissions)
            }
        }
    }

    @Test
    fun largeTextRequestUsesAnAccessibleEndAccessActionAndAnUnclippedTitle() {
        SwingUtilities.invokeAndWait {
            var ended = false
            scene(width = 360, height = 800, scale = 2f) {
                PhoneShareContent(phoneReview(), false, {}, { ended = true })
            }.use { scene ->
                scene.frame("request-large")
                assertWhole(scene.textNode("Fill from phone"))
                val check = scene.find("Check the browser’s address bar.").boundsInRoot
                assertTrue(check.bottom <= scene.find("Deny").boundsInRoot.top)
                scene.icon("End access")
                assertTrue(ended)
            }
        }
    }
}

class PerformanceVaultShareScreenTest {
    @Test
    fun inspectingLongFieldNamesDoesNotChangeTheSendSelection() {
        SwingUtilities.invokeAndWait {
            val prefix = "س".repeat(511)
            val rows = listOf(WebRow(prefix + "🙂1", "First"), WebRow(prefix + "🙂2", "Second"))
            var submitted: List<Int>? = null
            val view = WebView(WebStage.SELECT, "Payroll", rows) { _, selection -> submitted = selection }
            scene(large = true, width = 620, height = 2000) { WebShareContent(view, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.find("Full name of field 1")
                scene.click("Full name of field 2")
                scene.frame()
                scene.showLastNameBlock("🙂2")
                assertTrue(SemanticsProperties.Disabled in scene.find("Review selection").config)
                scene.click("Second")
                scene.frame()
                scene.click("Review selection")
                assertEquals(listOf(1), submitted)
            }
        }
    }

    @Test
    fun largeAccountsArePreparedOnceWithoutRememberingConsent() {
        SwingUtilities.invokeAndWait {
            val reads = AtomicInteger()
            val source = List(200) { i ->
                val kind = if (i == 0) PhoneLogin.Kind.MATCHED else PhoneLogin.Kind.SCOPE_ONLY
                PhoneLogin(SharedItem("work", "$i", "1"), "Login $i", "Work", kind, reprompt = false)
            }
            val logins = object : AbstractList<PhoneLogin>() {
                override val size get() = source.size

                override fun get(index: Int): PhoneLogin {
                    if (!SwingUtilities.isEventDispatchThread()) reads.incrementAndGet()
                    return source[index]
                }
            }
            val request = ShareMessage.Fill(1, "https://example.com/", listOf("password"))
            val review = PhoneReview(request, true, logins) { _, _ -> }
            val state = PhoneShareState(PhoneStage.REVIEW, review = review)
            val all = "Select all eligible logins in this account"
            scene(height = 1400) { PhoneShareContent(state, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.click("Login 0")
                scene.frame()
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                scene.awaitText(all)
                scene.click(all)
                scene.frame()
                scene.find("200 logins selected")
                scene.click("Fill once")
                scene.frame()
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                scene.find(all)
                scene.find("1 login selected")
                assertEquals(source.size, reads.get())
            }
        }
    }

    @Test
    fun largePickerSearchCancelsOldWorkAndKeepsTheOriginalRowIndex() {
        SwingUtilities.invokeAndWait {
            val scanning = CountDownLatch(1)
            val release = CountDownLatch(1)
            val source = List(1000) { index ->
                WebRow("Item $index", if (index == 700) "Personal" else "Work", type = DSecret.Type.Login)
            }
            val rows = object : AbstractList<WebRow>() {
                override val size get() = source.size

                override fun get(index: Int): WebRow {
                    if (index == 500 && scanning.count > 0 && !SwingUtilities.isEventDispatchThread()) {
                        scanning.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    }
                    return source[index]
                }
            }
            var picked: List<Int>? = null
            val picker = WebView(WebStage.PICK, rows = rows) { _, indices -> picked = indices }
            scene { WebShareContent(picker, false, {}, {}) }.use { scene ->
                scene.frame()
                scene.find("Item 0")
                try {
                    scene.enter("No such item")
                    scene.frame()
                    assertTrue(scanning.await(5, TimeUnit.SECONDS))
                    assertFalse(scene.has("Item 0"))
                    scene.enter("  PERSONAL ")
                    scene.frame()
                    // The second result must be usable while the cancelled search is still blocked.
                    scene.awaitText("Item 700")
                } finally {
                    release.countDown()
                }
                scene.frame()
                assertFalse(scene.has("No matches"))
                scene.click("Item 700")
                assertEquals(listOf(700), picked)
                scene.enter(" ")
                scene.frame()
                scene.find("Item 0")
            }
        }
    }

    private fun ImageComposeScene.awaitText(title: String) {
        repeat(60) {
            if (has(title)) return
            frame()
        }
        find(title)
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
                scene.find("FIELDS")
                scene.find("ATTACHMENTS")
                scene.find(
                    "Up to 1 field and 2 attachments per transfer (1.0 KiB total). " +
                        "Only synced attachments can be sent.",
                )
                scene.click("Username")
                scene.frame()
                scene.find("1 field")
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
                scene.find("1 attachment\nEstimated file size · 512.0 KiB")
                scene.click("Username")
                seconds.intValue--
                scene.frame("web-edit")
                scene.find("1 field · 1 attachment\nEstimated file size · 512.0 KiB")
                scene.find("2:49 remaining")
                val back = scene.mergedNodes().first {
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
                scene.find("Connect device")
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
                scene.find("Confirm your identity")
                assertFalse(scene.mergedNodes().any { SemanticsActions.SetText in it.config })
                var submitted: String? = null
                view.value = WebView(WebStage.REVIEW, "Payroll", rows) { text, _ -> submitted = text }
                scene.frame()
                assertFalse(scene.mergedNodes().any { SemanticsProperties.Password in it.config })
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
                    assertFalse(scene.has("Item delivered"))
                    assertFalse(scene.has("Send once"))
                }
            }
        }
    }
}

private const val DESTINATION_CHECK = "Check that you’re sending this data to the right device."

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
                scene(large = large) { PhoneShareContent(state.value, false, {}, {}) { 56 } }.use { scene ->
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
                val exit = when (stage) {
                    PhoneStage.CONNECTING -> "Cancel"
                    PhoneStage.READY -> "End access"
                    else -> "Done"
                }
                scene { PhoneShareContent(PhoneShareState(stage), true, {}, {}) { 56 } }.use { scene ->
                    scene.frame("browser-" + stage.name.lowercase())
                    scene.assertShareBar(false)
                    assertTrue(scene.find(title).boundsInRoot.center.y in 280f..540f)
                    assertEquals(ready, scene.has("0:56 remaining"))
                    scene.find(exit)
                    assertEquals(ready, scene.has("End access"))
                    assertFalse(scene.has("Closing in 0:10"))
                }
            }
        }
    }

    @Test
    fun compactRequestKeepsBothActionsVisibleAndTheGuidanceInTheList() {
        SwingUtilities.invokeAndWait {
            scene(width = 640, height = 360) { PhoneShareContent(phoneReview(), false, {}, {}) { 56 } }.use { scene ->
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
            scene { PhoneShareContent(state, false, {}, {}) { 56 } }.use { scene ->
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
                assertFalse(scene.has("Full address"))
                assertEquals(timer, scene.find("0:56 remaining").boundsInRoot)
                val note = scene.find(warning).boundsInRoot
                assertTrue(note.height > 0 && note.bottom <= scene.find("1 login selected").boundsInRoot.top)
                assertFalse(scene.mergedNodes().any { SemanticsActions.SetText in it.config })
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.constraints = Constraints(maxWidth = 390, maxHeight = 360)
                scene.frame()
                scene.scrollToRetentionNote(compact = true)
                scene.frame("browser-review-short")
                val retention = scene.find("The browser can keep your password after access ends.")
                assertTrue(retention.boundsInRoot.height > 0)
                val check = scene.find("Check the browser’s address bar.").boundsInRoot
                assertTrue(retention.boundsInRoot.bottom <= check.top)
                assertTrue(check.bottom <= scene.find("Deny").boundsInRoot.top)
                val approve = scene.find("Approve and fill")
                assertTrue(approve.boundsInRoot.bottom <= 360f)
                assertFalse(SemanticsProperties.Disabled in approve.config)
            }
        }
    }

    private fun ImageComposeScene.scrollToRetentionNote(compact: Boolean) {
        val list = mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(if (compact) 10 else 9))
    }

    @Test
    fun checkingLabelsTheProgressIndicatorAndKeepsTheExitAction() {
        SwingUtilities.invokeAndWait {
            var ended = false
            scene {
                PhoneShareContent(PhoneShareState(PhoneStage.CHECKING), false, {}, { ended = true })
            }.use { scene ->
                scene.frame("phone-checking")
                scene.find("Checking the request…")
                scene.mergedNodes().single { SemanticsProperties.ProgressBarRangeInfo in it.config }
                scene.click("End access")
                assertTrue(ended)
            }
        }
    }
}

class PhoneFillConsentVaultShareScreenTest {
    @Test
    fun fillRequestShowsTheEntireAddressLeftToRightBeforeChoosingALogin() {
        SwingUtilities.invokeAndWait {
            val state = phoneReview()
            val address = checkNotNull(state.review).origin
            val cases = mapOf("request" to 1f, "request-rtl" to 1.5f, "request-large" to 2f)
            for ((name, scale) in cases) {
                scene(large = scale > 1f, scale = scale) {
                    PhoneShareContent(state, true, {}, {}) { 56 }
                }.use { scene ->
                    scene.frame(name)
                    scene.find("Username · Password")
                    val node = scene.find(address)
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                    val layout = layouts.single { it.layoutInput.text.text == address }
                    assertEquals(ResolvedTextDirection.Ltr, layout.getParagraphDirection(0))
                    assertFalse(layout.hasVisualOverflow)
                    assertEquals(address.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
                    for (line in 1 until layout.lineCount) {
                        val start = layout.getLineStart(line)
                        assertTrue(address[start - 1] in "./", "Unexpected address break at $start (scale $scale)")
                    }
                    assertTrue(SemanticsProperties.Disabled in scene.find("Fill once").config)
                }
            }
        }
    }

    @Test
    fun oversizedOriginLabelsRemainCompleteAndKeepThePort() {
        SwingUtilities.invokeAndWait {
            val address = "https://averylongsinglehostlabelwithnobreaks.example.org:8443"
            val state = phoneReview(origin = address)
            scene(large = true, width = 320, scale = 2f) {
                PhoneShareContent(state, true, {}, {}) { 56 }
            }.use { scene ->
                scene.frame("request-long-origin")
                val layout = scene.textNode(address).textLayout()
                assertEquals(address, layout.layoutInput.text.text)
                assertFalse(layout.hasVisualOverflow)
                assertEquals(address.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
                assertEquals(layout.getLineForOffset(address.indexOf("8443")), layout.lineCount - 1)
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
            scene(height = 1650) { PhoneShareContent(state.value, true, {}, {}) { 56 } }.use { scene ->
                scene.frame("phone-login-sections")
                scene.find("CHOOSE A LOGIN")
                scene.find("SUGGESTED")
                assertFalse(scene.has(address))
                assertEquals("Collapsed", scene.find("Full address").config[SemanticsProperties.StateDescription])
                scene.click("Full address")
                scene.frame()
                assertEquals("Expanded", scene.find("Full address").config[SemanticsProperties.StateDescription])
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
                scene(height = 1400) { PhoneShareContent(state, false, {}, {}) { 56 } }.use { scene ->
                    scene.frame()
                    assertTrue(SemanticsProperties.Disabled in scene.find("Fill once").config)
                    scene.click(login.title)
                    scene.frame()
                    if (timed) {
                        scene.click("Allow requests for 5 minutes")
                        scene.frame()
                    }
                    assertTrue(decisions.isEmpty())
                    assertFalse(scene.mergedNodes().any { SemanticsActions.SetText in it.config })
                    scene.find("The browser can keep your password after access ends.")
                    val button = if (timed) "Approve and fill" else "Fill once"
                    val action = scene.mergedNodes().single {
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
            val seconds = mutableIntStateOf(56)
            scene(height = 1400) { PhoneShareContent(state.value, true, {}, {}) { seconds.intValue } }.use { scene ->
                scene.frame()
                scene.find("Deny")
                scene.click("Payroll · alice")
                scene.frame()
                assertTrue(
                    scene.mergedNodes().any {
                        it.contains("Fill once") && it.config.getOrNull(SemanticsProperties.Selected) == true
                    },
                )
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                scene.click("Select all eligible logins in this account")
                scene.frame("scope")
                val locked = scene.mergedNodes().single {
                    it.contains("Payroll · alice") && SemanticsProperties.ToggleableState in it.config
                }
                assertEquals(ToggleableState.On, locked.config[SemanticsProperties.ToggleableState])
                assertTrue(SemanticsProperties.Disabled in locked.config)
                scene.find("2 logins selected")
                scene.find("Required for this fill")
                assertFalse(scene.mergedNodes().any { SemanticsActions.SetText in it.config })
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                seconds.intValue = 42
                scene.frame()
                scene.find("0:42 remaining")
                scene.find("2 logins selected")
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.click("Select all eligible logins in this account")
                scene.frame()
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                scene.find("1 login selected")
                scene.click("Payroll · bob")
                scene.frame()
                assertFalse(scene.mergedNodes().any { SemanticsProperties.Password in it.config })
                scene.click("Allow requests for 5 minutes")
                scene.frame()
                assertFalse(SemanticsProperties.Disabled in scene.find("Approve and fill").config)
                assertFalse(scene.has("2 logins selected"))
                assertFalse(scene.has("Mail · alice"))
                state.value = phoneReview()
                scene.frame()
                assertFalse(scene.has("Allow requests for 5 minutes"))
                assertFalse(scene.mergedNodes().any { SemanticsProperties.Password in it.config })
            }
        }
    }
}

class ScannedAuthenticatorVaultShareScreenTest {
    @Test
    fun completionIsCenteredAnnouncedAndClosedWithDone() {
        SwingUtilities.invokeAndWait {
            for (large in listOf(false, true)) {
                val intents = mutableListOf<NavigationIntent>()
                scene(large = large, scale = if (large) 2f else 1f) {
                    NavigationController(canPop = flowOf(true), handle = {
                        intents.add(it)
                        null
                    }) {
                        ScannedAuthenticatorContent(AuthenticatorView(AuthenticatorStep.SAVED))
                    }
                }.use { scene ->
                    scene.frame()
                    val result = scene.find("Authenticator key saved")
                    assertTrue(result.boundsInRoot.center.y in 300f..540f)
                    assertTrue(SemanticsProperties.Heading in result.config)
                    assertEquals(LiveRegionMode.Polite, result.config[SemanticsProperties.LiveRegion])
                    assertTrue(intents.isEmpty())
                    scene.click("Done")
                    assertEquals(NavigationIntent.Pop, intents.single())
                }
            }
        }
    }

    @Test
    fun choosingAnotherItemDoesNotSubmitTheReplacement() {
        SwingUtilities.invokeAndWait {
            val decisions = mutableListOf<Pair<Int, String>>()
            val view = AuthenticatorView(
                step = AuthenticatorStep.CONFIRM,
                title = "Mail",
                rows = listOf(AuthenticatorRow("Work", "alex@example.org", replaces = true, reprompt = true)),
                submit = { index, password -> decisions += index to password },
            )
            scene { ScannedAuthenticatorContent(view) }.use { scene ->
                scene.frame()
                val primary = scene.find("Replace authenticator key")
                assertTrue(SemanticsProperties.Disabled in primary.config)
                assertTrue(scene.find("Choose an item").boundsInRoot.bottom <= primary.boundsInRoot.top)
                scene.click("Choose an item")
                assertEquals(listOf(ScanAuthenticator.BACK to ""), decisions)
            }
        }
    }
}

class ItemReceiveLifecycleTest {
    @Test
    fun onlyTheMainDevelopmentVaultOffersReceiveEvenWithoutAScanner() {
        val harness = VaultListTestHarness(VaultListFixtures.benchmarkSlice(itemCount = 30))
        try {
            for (main in listOf(true, false)) {
                harness.run(args = VaultRoute.Args(main = main)) {
                    val state = awaitState { it.actions.isNotEmpty() }
                    val actions = state.actions.filterIsInstance<FlatItemAction>()
                    assertFalse(actions.any { it.id == "vaultList.shareWeb" })
                    val receive = actions.singleOrNull { it.id == "vaultList.receiveItem" }
                    assertEquals(main && !isRelease, receive != null)
                    if (receive != null) {
                        assertNotNull(receive.onClick).invoke()
                        val intent = navigation.intents.single() as NavigationIntent.NavigateToRoute
                        assertTrue(intent.route is ItemReceiveRoute)
                    }
                }
            }
        } finally {
            harness.koin.close()
        }
    }

    @Test
    fun backgroundBeforeDelayedStartupInvalidatesTheInvitation() {
        SwingUtilities.invokeAndWait {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry.createUnsafe(this)
            }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val route = ItemReceiveRoute("original")
            scene {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    route.ObservePresentation()
                }
            }.use { scene ->
                scene.frame()
                owner.lifecycle.currentState = Lifecycle.State.CREATED
                assertFalse(route.claimInvitation("original"))
            }
        }
    }

    @Test
    fun pausingTheReviewMasksRevealedEditorFields() {
        SwingUtilities.invokeAndWait {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry.createUnsafe(this)
            }
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val hidden = VisibilityState()
            scene {
                CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalMaskOnFocusLoss provides true) {
                    VisibilityToggle(hidden)
                }
            }.use { scene ->
                scene.frame()
                hidden.isVisible = true
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                assertFalse(hidden.isVisible)
            }
        }
    }
}

class ItemReceiveScreenTest {
    @Test
    fun shortWindowsShowTheCurrentStepAboveTheActionAtLargeTextSizes() {
        SwingUtilities.invokeAndWait {
            val actions = ReceiveActions({}, {}, {}, {}, {}, null, null)
            val steps = listOf(
                Triple(ReceiveStage.FAILED, "Could not receive the item", "Retry"),
                Triple(ReceiveStage.CONFIRM, "Confirm on the sending phone", "Cancel"),
                Triple(ReceiveStage.READY, "Waiting for the sender", "Cancel"),
                Triple(ReceiveStage.PREPARING, "Preparing on the sending phone…", "Cancel"),
                Triple(ReceiveStage.RECEIVING, "Receiving item…", "Cancel"),
                Triple(ReceiveStage.CONNECTING, "Connecting…", "Cancel"),
                Triple(ReceiveStage.CLEARED, "Temporary copy cleared", "Done"),
            )
            for ((height, scale) in listOf(304 to 1.5f, 364 to 2f)) {
                for ((step, message, action) in steps) {
                    scene(width = 384, height = height, scale = scale) {
                        ItemReceiveContent(ReceiveState(step), 32, actions)
                    }.use { scene ->
                        scene.frame("receive-$step-$height")
                        val heading = scene.find(message)
                        val visible = heading.boundsInRoot
                        val button = scene.find(action).boundsInRoot
                        assertEquals(heading.size.height.toFloat(), visible.height, 1f, message)
                        assertTrue(visible.bottom <= button.top, "$message $visible above $button")
                    }
                }
            }
        }
    }

    @Test
    fun shortWindowsLeaveRoomToReadAndScrollTheReceivedSelection() {
        SwingUtilities.invokeAndWait {
            val state = ReceiveState(
                ReceiveStage.RECEIVED,
                fields = listOf(ReceiveField("Username")),
                files = listOf(ReceiveFile("Sample.bin", "1 KiB")),
            )
            val calls = mutableListOf<String>()
            val actions = ReceiveActions(
                dismiss = { calls += "clear" },
                retry = {},
                verify = {},
                toggle = {},
                copy = {},
                save = { calls += "file" },
                review = { calls += "review" },
            )
            for ((height, scale) in listOf(304 to 1.5f, 364 to 2f)) {
                scene(width = 384, height = height, scale = scale) {
                    ItemReceiveContent(state, 300, actions)
                }.use { scene ->
                    scene.frame("receive-result-$height")
                    val review = scene.find("Save to vault").boundsInRoot
                    val field = scene.find("Username")
                    assertFalse(scene.has("Clears in 5:00"))
                    assertTrue(scene.find("Item received").boundsInRoot.bottom <= field.boundsInRoot.top)
                    assertTrue(field.boundsInRoot.bottom <= review.top)
                    assertEquals(field.size.height.toFloat(), field.boundsInRoot.height, 1f)
                    val list = scene.mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
                    assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(2))
                    scene.frame("receive-file-$height")
                    val file = scene.nodeWithDescription("Save Sample.bin").boundsInRoot
                    assertTrue(file.top >= scene.find("Item received").boundsInRoot.bottom && file.bottom <= review.top)
                    scene.icon("Save Sample.bin")
                    scene.click("Save to vault")
                    scene.click("Clear")
                    assertEquals(listOf("file", "review", "clear"), calls)
                    calls.clear()
                }
            }
        }
    }

    @Test
    fun compactCodeAndFailureScreensCanDismissWithoutAParentBackButton() {
        SwingUtilities.invokeAndWait {
            var dismissed = 0
            val actions = ReceiveActions({ dismissed++ }, {}, {}, {}, {}, null, null)
            for (stage in listOf(ReceiveStage.CODE, ReceiveStage.FAILED)) {
                scene(width = 530, height = 320) {
                    ItemReceiveContent(ReceiveState(stage), 24, actions)
                }.use { scene ->
                    scene.frame()
                    scene.icon("Back")
                }
            }
            assertEquals(2, dismissed)
        }
    }

    @Test
    fun renderedInvitationCanBeScannedAtNormalAndDoubleTextSize() {
        SwingUtilities.invokeAndWait {
            val code = ShareInvite.web(1_700_000_000_000, ByteArray(32) { 1 }, ByteArray(32) { 2 }).encode()
            val state = ReceiveState(ReceiveStage.SCAN, invitation = code)
            val module = module { single<GetBarcodeImage> { GetBarcodeImageJvm(Dispatchers.Unconfined) } }
            val koin = Koin().apply { loadModules(listOf(module)) }
            try {
                for ((width, height, scale) in listOf(
                    Triple(360, 800, 1f),
                    Triple(360, 800, 2f),
                    Triple(320, 320, 2f),
                    Triple(384, 364, 2f),
                    Triple(540, 320, 1.5f),
                    Triple(720, 304, 1f),
                )) {
                    scene(width = width, height = height, scale = scale) {
                        KoinContext(koin) {
                            ItemReceiveContent(state, 118, ReceiveActions({}, {}, {}, {}, {}, {}, {}))
                        }
                    }.use { scene ->
                        scene.frame("receive-invitation-$width-$height-$scale")
                        if (width <= 384 && height <= 364) {
                            val clock = scene.find("1:58 remaining")
                            assertEquals(clock.size.height.toFloat(), clock.boundsInRoot.height, 1f)
                            assertTrue(clock.boundsInRoot.bottom <= scene.find("Cancel").boundsInRoot.top)
                        }
                        assertFalse(scene.has(code))
                        assertTrue(scene.find("Cancel").boundsInRoot.bottom <= height)
                        scene.render(time).use { image ->
                            val png = image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
                            val pixels = BufferedImageLuminanceSource(ImageIO.read(png.inputStream()))
                            assertEquals(code, scanBarcodeFromXzingBitmap(BinaryBitmap(HybridBinarizer(pixels))))
                        }
                        scene.assertScanInstructions(width, height, scale)
                    }
                }
            } finally {
                koin.close()
            }
        }
    }

    private fun ImageComposeScene.assertScanInstructions(
        width: Int,
        height: Int,
        scale: Float,
    ) {
        val instructions = "On the sending phone, open the Keyguard vault and tap Scan QR code."
        if (height < 800) {
            val body = mergedNodes().single { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val scroll = body.config[SemanticsActions.ScrollBy].action!!
            val range = body.config[SemanticsProperties.VerticalScrollAxisRange]
            val distance = minOf(textNode(instructions).positionInRoot.y, range.maxValue())
            if (distance > 0f) assertTrue(scroll(0f, distance))
            frame("receive-instructions-$width-$height-$scale")
        }
        // A short window may need to scroll between the code and the scan instructions.
        val text = textNode(instructions)
        assertEquals(text.size.height.toFloat(), text.boundsInRoot.height, 1f)
        assertTrue(text.boundsInRoot.top >= 0f)
        assertTrue(text.boundsInRoot.bottom <= find("Cancel").boundsInRoot.top)
    }

    @Test
    fun verifyRequiresSixDigitsAndPreservesLeadingZeros() {
        SwingUtilities.invokeAndWait {
            val attempts = mutableListOf<String>()
            val actions = ReceiveActions({}, {}, { attempts += it }, {}, {}, {}, {})
            scene {
                ItemReceiveContent(ReceiveState(ReceiveStage.CODE), 70, actions)
            }.use { scene ->
                scene.frame("receive-code")
                scene.find("Verify the connection")
                assertTrue(SemanticsProperties.Disabled in scene.find("Verify").config)
            }
            scene(large = true, scale = 2f) {
                ItemReceiveContent(ReceiveState(ReceiveStage.CODE), 70, actions)
            }.use { scene ->
                scene.frame()
                for (input in listOf("12345", "12345b", "1234567")) {
                    scene.enter(input)
                    scene.frame()
                    assertTrue(SemanticsProperties.Disabled in scene.find("Verify").config)
                }
                scene.enter("003201")
                scene.frame()
                assertTrue(scene.find("1:10 remaining").boundsInRoot.bottom <= scene.find("Verify").boundsInRoot.top)
                scene.click("Verify")
                assertEquals(listOf("003201"), attempts)
            }
            // The landscape keyboard can leave less space than the toolbar and bottom bar occupy together.
            scene(width = 384, height = 116, scale = 2f) {
                ItemReceiveContent(ReceiveState(ReceiveStage.CODE), 70, actions)
            }.use { scene ->
                scene.frame()
                assertTrue(SemanticsProperties.Disabled in scene.nodeWithDescription("Verify").config)
                scene.enter("012345")
                scene.frame("receive-verify-short")
                val input = scene.mergedNodes().single { SemanticsActions.SetText in it.config }
                val bounds = input.boundsInRoot
                assertEquals(input.size.height.toFloat(), bounds.height, 1f)
                assertTrue(bounds.top >= 0f && bounds.bottom <= 116f && bounds.height > 0f, "$bounds")
                assertTrue(scene.nodeWithDescription("Back").boundsInRoot.right <= bounds.left)
                assertTrue(scene.nodeWithDescription("Verify").boundsInRoot.left >= bounds.right)
                scene.icon("Verify")
                assertEquals(listOf("003201", "012345"), attempts)
            }
        }
    }

    @Test
    fun receivingShowsProgressAndTimeRemainingTogether() {
        SwingUtilities.invokeAndWait {
            val state = ReceiveState(ReceiveStage.RECEIVING, progress = 43)
            scene {
                ItemReceiveContent(state, 75, ReceiveActions({}, {}, {}, {}, {}, null, null))
            }.use { scene ->
                scene.frame("receive-progress")
                scene.find("Receiving · 43%")
                scene.find("Keep this screen open until the transfer finishes.")
                assertEquals(ProgressBarRangeInfo(0.43f, 0f..1f), scene.progress())
                assertTrue(scene.find("1:15 remaining").boundsInRoot.bottom < scene.find("Cancel").boundsInRoot.top)
            }
        }
    }
}

class ItemReceiveResultScreenTest {
    @Test
    fun receivedItemsScrollAcrossTheFullWidthOfAWideWindow() {
        SwingUtilities.invokeAndWait {
            val fields = List(24) { ReceiveField("Label $it") }
            val state = ReceiveState(ReceiveStage.RECEIVED, fields = fields)
            scene(width = 1200, height = 600) {
                ItemReceiveContent(state, 300, ReceiveActions({}, {}, {}, {}, {}, null, null))
            }.use { scene ->
                scene.frame("receive-wide")
                val list = scene.mergedNodes().single { SemanticsActions.ScrollToIndex in it.config }
                assertEquals(1200f, list.boundsInRoot.width)
                val row = scene.find("Label 0").boundsInRoot
                val copy = scene.nodeWithDescription("Copy Label 0").boundsInRoot
                assertTrue(row.left > 200f && copy.right < 1000f)
                assertEquals(600f, (row.left + copy.right) / 2, 16f)
                assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(fields.lastIndex))
                scene.frame()
                scene.find("Label 23")
            }
        }
    }

    @Test
    fun longNamesUseABoundedPreviewForDisplayAndActions() {
        SwingUtilities.invokeAndWait {
            val prefix = "A".repeat(512)
            val field = ReceiveField(prefix + "end")
            val state = ReceiveState(ReceiveStage.RECEIVED, fields = listOf(field))
            val copies = mutableListOf<Int>()
            val actions = ReceiveActions({}, {}, {}, {}, { copies += it }, null, null)
            scene(width = 700, height = 1100) { ItemReceiveContent(state, 0, actions) }.use { scene ->
                scene.frame()
                scene.find("$prefix…")
                assertFalse(scene.has(field.label))
                scene.icon("Copy $prefix…")
                assertEquals(listOf(0), copies)
                scene.click("Full name of field 1")
                scene.frame()
                scene.showLastNameBlock("end")
                scene.click("Full name of field 1")
                scene.frame()
                assertFalse(scene.has("end"))
                assertEquals(prefix + "end", field.label)
            }
        }
    }

    @Test
    fun temporaryFieldsAndFilesHaveIndependentActionsAndDisappearOnClear() {
        SwingUtilities.invokeAndWait {
            val calls = mutableListOf<String>()
            fun state(value: String?) = ReceiveState(
                ReceiveStage.RECEIVED,
                fields = listOf(ReceiveField("Username", value), ReceiveField("Password")),
                files = listOf(ReceiveFile("Recovery.pdf", "2 KiB")),
            )
            val view = mutableStateOf(state(null))
            val actions = ReceiveActions(
                dismiss = { view.value = ReceiveState(ReceiveStage.CLEARED) },
                retry = {},
                verify = {},
                toggle = {
                    calls += "toggle:$it"
                    view.value = state(if (view.value.fields[it].revealed == null) "secret" else null)
                },
                copy = { calls += "copy:$it" },
                save = { calls += "save:$it" },
                review = { calls += "review" },
            )
            scene { ItemReceiveContent(view.value, 300, actions) }.use { scene ->
                scene.frame("receive-masked")
                scene.find("ATTACHMENTS")
                assertFalse(scene.has("Clears in 5:00"))
                assertFalse(scene.has("Clearing this screen keeps saved items, files and clipboard copies."))
                assertEquals(2, scene.mergedNodes().count { it.contains(concealedText()) })
                assertFalse(scene.has("Hidden"))
                assertFalse(scene.has("secret"))
                scene.icon("Copy Password")
                scene.icon("Reveal Username")
                // The vault replaces mask characters progressively, without fading in the full value.
                val animated = (0..10).any {
                    time += 16_000_000
                    scene.render(time).close()
                    scene.mergedNodes().any { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text ->
                            text.startsWith("s") && text.endsWith(concealedText().last())
                        }
                    }
                }
                assertTrue(animated)
                scene.frame("receive-revealed")
                scene.find("secret")
                assertFalse(
                    scene.mergedNodes().any { node ->
                        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { "secret" in it }
                    },
                )
                scene.icon("Hide Username")
                scene.frame()
                assertFalse(scene.has("secret"))
                assertEquals(2, scene.mergedNodes().count { it.contains(concealedText()) })
                scene.icon("Save Recovery.pdf")
                scene.click("Save to vault")
                assertEquals(listOf("copy:1", "toggle:0", "toggle:0", "save:0", "review"), calls)
                scene.click("Clear")
                scene.frame()
                scene.find("Temporary copy cleared")
                assertFalse(scene.has("Username") || scene.has("Password") || scene.has("Recovery.pdf"))
            }
        }
    }

    @Test
    fun longNotesAreReadableToTheEndAndCanStillBeHidden() {
        val singleLine = "a".repeat(255) + "🔑".repeat(200)
        assertEquals(singleLine, receiveValueBlocks(singleLine).joinToString(""))
        val note = List(300) { "Line $it" }.joinToString("\n")
        val blocks = receiveValueBlocks(note)
        assertEquals(note, blocks.joinToString("\n"))
        SwingUtilities.invokeAndWait {
            val shown = mutableStateOf(false)
            val actions = ReceiveActions({}, {}, {}, { shown.value = !shown.value }, {}, null, {})
            scene {
                val field = ReceiveField("Notes", note.takeIf { shown.value })
                ItemReceiveContent(ReceiveState(ReceiveStage.RECEIVED, fields = listOf(field)), 82, actions)
            }.use { scene ->
                scene.frame()
                scene.find(concealedText())
                scene.icon("Reveal Notes")
                scene.frame()
                scene.frame("receive-long-note")
                val list = scene.mergedNodes().last { SemanticsActions.ScrollToIndex in it.config }
                assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(blocks.lastIndex))
                scene.frame()
                scene.find(blocks.last())
                scene.icon("Hide Notes")
                scene.frame()
                assertFalse(scene.has(blocks.last()))
                scene.find(concealedText())
            }
        }
    }

    @Test
    fun aShortNoteWithManyLinesKeepsItsActionsVisibleAtLargeTextSizes() {
        val note = List(50) { "L$it" }.joinToString("\n")
        assertEquals(1, receiveValueBlocks(note).size)
        SwingUtilities.invokeAndWait {
            val shown = mutableStateOf(false)
            val actions = ReceiveActions({}, {}, {}, { shown.value = !shown.value }, {}, null, {})
            scene(width = 360, height = 800, scale = 2f) {
                val field = ReceiveField("Notes", note.takeIf { shown.value })
                ItemReceiveContent(ReceiveState(ReceiveStage.RECEIVED, fields = listOf(field)), 0, actions)
            }.use { scene ->
                scene.frame()
                scene.icon("Reveal Notes")
                scene.frame()
                scene.frame("receive-multiline")
                val row = scene.find(note)
                val range = row.config[SemanticsProperties.VerticalScrollAxisRange]
                assertTrue(range.maxValue() > 0)
                assertEquals(240f, scene.textNode(note).boundsInRoot.height, 1f)
                assertTrue(row.config[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
                scene.frame()
                scene.frame("receive-multiline-end")
                assertEquals(range.maxValue(), range.value(), 1f)
                for (label in listOf("Hide Notes", "Copy Notes")) {
                    val control = scene.nodeWithDescription(label)
                    assertEquals(control.size.height.toFloat(), control.boundsInRoot.height, 1f)
                    assertTrue(control.boundsInRoot.bottom <= scene.find("Clear").boundsInRoot.top)
                }
                scene.icon("Hide Notes")
                scene.frame()
                scene.find(concealedText())
                assertFalse(scene.has(note))
            }
        }
    }

    @Test
    fun filesAloneAndRetryAfterFailure() {
        SwingUtilities.invokeAndWait {
            val view = mutableStateOf(ReceiveState(ReceiveStage.FAILED))
            val actions = ReceiveActions(
                dismiss = {},
                retry = {
                    view.value = ReceiveState(ReceiveStage.RECEIVED, files = listOf(ReceiveFile("Key.bin", "0 B")))
                },
                verify = {},
                toggle = {},
                copy = {},
                save = null,
                review = {},
            )
            scene { ItemReceiveContent(view.value, 25, actions) }.use { scene ->
                scene.frame()
                scene.click("Retry")
                scene.frame()
                scene.find("Key.bin")
                scene.find("Save to vault")
                assertFalse(scene.has(concealedText()))
                assertTrue(SemanticsProperties.Disabled in scene.nodeWithDescription("Save Key.bin").config)
            }
        }
    }
}

private fun ImageComposeScene.icon(description: String) {
    val node = nodeWithDescription(description)
    assertTrue(node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true, description)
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
    origin: String = "https://payroll.accounts.example.com:8443",
    decide: (PhoneLogin?, List<PhoneLogin>) -> Unit = { _, _ -> },
): PhoneShareState {
    val request = ShareMessage.Fill(1, "$origin/sign-in?work=1#user", listOf("username", "password"))
    val mail = if (suggested) PhoneLogin.Kind.SUGGESTED else PhoneLogin.Kind.SCOPE_ONLY
    val logins = listOf(
        PhoneLogin(SharedItem("a", "1", "1"), "Payroll · alice", "Work", PhoneLogin.Kind.MATCHED, reprompt = true),
        PhoneLogin(SharedItem("a", "2", "1"), "Mail · alice", "Work", mail, reprompt = false),
        PhoneLogin(SharedItem("b", "3", "1"), "Payroll · bob", "Personal", PhoneLogin.Kind.MATCHED, reprompt = false),
    )
    return PhoneShareState(
        PhoneStage.REVIEW,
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

private fun SemanticsNode.contains(title: String) =
    config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true

private fun ImageComposeScene.progress() =
    mergedNodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) }.single()

private fun ImageComposeScene.showLastNameBlock(text: String) {
    val lists = mergedNodes().filter { SemanticsActions.ScrollToIndex in it.config }
    assertEquals(2, lists.size)
    assertTrue(lists.last().config[SemanticsActions.ScrollToIndex].action!!.invoke(2))
    frame()
    find(text)
}

private fun ImageComposeScene.has(title: String) = nodeWithTextOrNull(title) != null

private fun ImageComposeScene.find(title: String) = nodeWithText(title)

private fun ImageComposeScene.enter(value: String) {
    val input = mergedNodes().single { SemanticsActions.SetText in it.config }
    assertTrue(input.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value)))
}

private fun ImageComposeScene.click(title: String) {
    val node = find(title)
    assertTrue(node.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke() == true, title)
}
