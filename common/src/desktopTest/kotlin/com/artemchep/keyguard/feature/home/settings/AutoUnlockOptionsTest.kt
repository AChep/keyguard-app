package com.artemchep.keyguard.feature.home.settings

import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.AutoUnlockSettings
import com.artemchep.keyguard.common.model.UnlockMethodStatus
import com.artemchep.keyguard.common.model.UnlockMethods
import com.artemchep.keyguard.feature.home.settings.component.autoUnlockOptions
import com.artemchep.keyguard.platform.LeContext
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutoUnlockOptionsTest {
    private fun options(
        method: AutoUnlockMethod = AutoUnlockMethod.Biometric,
        biometric: Boolean = true,
        yubiKey: Boolean = false,
        fido2: Boolean = false,
        fallback: Boolean = true,
    ) = AutoUnlockSettings(method, fallback).resolve(
        UnlockMethods(
            biometric = UnlockMethodStatus(supported = true, enrolled = biometric),
            yubiKey = UnlockMethodStatus(supported = true, enrolled = yubiKey),
            fido2 = UnlockMethodStatus(supported = true, enrolled = fido2),
        ),
    )

    @Test
    fun pickerOffersNoneAndOnlyEnrolledMethods() = runTest {
        assertTrue(options(biometric = false).autoUnlockOptions(LeContext()).isEmpty())
        val all = options(AutoUnlockMethod.Fido2, yubiKey = true, fido2 = true).autoUnlockOptions(LeContext())
        assertEquals(AutoUnlockMethod.entries, all.map { it.method })
        assertEquals(AutoUnlockMethod.Fido2, all.single { it.selected }.method)
        assertTrue(all.all { it.title.isNotBlank() })
        val keyOnly = options(biometric = false, fido2 = true)
        val keyOptions = keyOnly.autoUnlockOptions(LeContext())
        assertEquals(listOf(AutoUnlockMethod.None, AutoUnlockMethod.Fido2), keyOptions.map { it.method })
        assertEquals(AutoUnlockMethod.None, keyOptions.single { it.selected }.method)
        assertNull(keyOnly.biometricFallback)
    }

    @Test
    fun biometricOnlyUsersCanTurnOffPromptsAndTurnThemBackOn() = runTest {
        val methods = listOf(AutoUnlockMethod.None, AutoUnlockMethod.Biometric)
        for (method in methods) {
            val choice = options(method)
            val picker = choice.autoUnlockOptions(LeContext())
            assertEquals(methods, picker.map { it.method })
            assertEquals(method, picker.single { it.selected }.method)
            assertNull(choice.biometricFallback)
        }
    }

    @Test
    fun fallbackSwitchRequiresBiometricsAndASelectedHardwareMethod() = runTest {
        for (method in AutoUnlockMethod.entries) {
            val choice = options(method, yubiKey = true, fido2 = true)
            assertEquals(if (method.isSecurityKey) true else null, choice.biometricFallback)
            assertNull(options(method, biometric = false, yubiKey = true, fido2 = true).biometricFallback)
        }
        val disabled = options(AutoUnlockMethod.YubiKey, yubiKey = true, fallback = false)
        assertEquals(false, disabled.biometricFallback)
    }

    @Test
    fun removedKeyRespectsFallbackPreference() = runTest {
        val enabled = options(AutoUnlockMethod.Fido2, yubiKey = true)
        assertEquals(AutoUnlockMethod.Biometric, enabled.selected)
        val disabled = options(AutoUnlockMethod.Fido2, yubiKey = true, fallback = false)
        assertEquals(AutoUnlockMethod.None, disabled.selected)
        assertNull(disabled.biometricFallback)
    }
}
