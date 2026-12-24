package com.artemchep.keyguard.test.sharing

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.artemchep.keyguard.android.BaseApp
import com.artemchep.keyguard.android.MainActivity
import com.artemchep.keyguard.feature.qr.ScanQrScreen
import com.artemchep.keyguard.feature.qr.ScanQrState
import com.artemchep.keyguard.feature.qr.VaultQrCapabilities
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.grant_permission
import com.artemchep.keyguard.res.scanqr_load_from_image
import com.artemchep.keyguard.res.scanqr_supported_title
import com.artemchep.keyguard.ui.theme.KeyguardTheme
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.compose.KoinIsolatedContext

@RunWith(AndroidJUnit4::class)
@MediumTest
class VaultScanGuideTest {
    @Test
    fun guideAndImagePickerAreAvailableBeforeCameraAccess() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val permission = instrumentation.targetContext.checkSelfPermission(Manifest.permission.CAMERA)
        assumeTrue(permission != PackageManager.PERMISSION_GRANTED)
        val device = UiDevice.getInstance(instrumentation)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    KoinIsolatedContext((activity.application as BaseApp).koinApplication) {
                        KeyguardTheme {
                            ScanQrScreen(
                                state = ScanQrState(),
                                onLoad = {},
                                capabilities = VaultQrCapabilities(webSharing = true, passkeys = true),
                            )
                        }
                    }
                }
            }
            val labels =
                listOf(
                    Res.string.grant_permission,
                    Res.string.scanqr_supported_title,
                    Res.string.scanqr_load_from_image,
                )
            for (label in labels) {
                val text = runBlocking { getString(label) }
                assertTrue(text, device.wait(Until.hasObject(By.text(text)), 10_000L))
            }
        }
    }
}
