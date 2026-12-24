package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.BiometricStatus
import com.artemchep.keyguard.common.model.Fingerprint
import com.artemchep.keyguard.common.model.FingerprintBiometric
import com.artemchep.keyguard.common.model.FingerprintFido2
import com.artemchep.keyguard.common.model.FingerprintPassword
import com.artemchep.keyguard.common.model.FingerprintYubiKey
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.MasterPasswordSalt
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.vault.FingerprintReadRepository
import com.artemchep.keyguard.common.usecase.BiometricStatusUseCase
import com.artemchep.keyguard.common.usecase.Fido2UnlockAvailability
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.YubiKeyUnlockAvailability
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class GetUnlockAvailabilityImplTest {
    private val enrolled = Fingerprint(
        master = FingerprintPassword.Wrapped(MasterKdf.Pbkdf2Legacy, MasterPasswordSalt(byteArrayOf()), byteArrayOf()),
        biometric = FingerprintBiometric(byteArrayOf(), byteArrayOf()),
        yubiKey = FingerprintYubiKey(2, byteArrayOf(), byteArrayOf(), ""),
        fido2 = FingerprintFido2("", "", "", ""),
    )
    private val fingerprint = MutableStateFlow<Fingerprint?>(enrolled)
    private val status = MutableStateFlow<BiometricStatus>(BiometricStatus.Available { error("unexpected prompt") })
    private val settings = SettingsRepositoryImpl(JsonKeyValueStore(), Json, Base64ServiceImpl())

    private fun availability(scope: CoroutineScope) = GetUnlockAvailabilityImpl(
        settings = settings,
        fingerprints = object : FingerprintReadRepository {
            override fun get() = fingerprint
        },
        biometricStatus = object : BiometricStatusUseCase {
            override fun invoke() = status
        },
        yubiKey = YubiKeyUnlockAvailability { false },
        fido2 = Fido2UnlockAvailability { true },
        scope = object : WindowCoroutineScope, CoroutineScope by scope {},
    )

    @Test
    fun availabilityTracksEnrollmentAndSupportWithoutChangingThePreference() = runTest {
        val get = availability(backgroundScope)
        settings.setAutoUnlockMethod(AutoUnlockMethod.Fido2).bind()
        val states = get().produceIn(backgroundScope)
        val initial = states.receive()
        assertTrue(initial.methods.yubiKey.enrolled)
        assertFalse(initial.methods.yubiKey.supported)
        assertEquals(listOf(AutoUnlockMethod.Biometric, AutoUnlockMethod.Fido2), initial.methods.available)
        assertEquals(AutoUnlockMethod.Fido2, initial.selected)
        assertEquals(true, initial.biometricFallback)

        fingerprint.value = enrolled.copy(fido2 = null)
        val removed = states.receive()
        assertEquals(AutoUnlockMethod.Biometric, removed.selected)
        assertNull(removed.biometricFallback)
        settings.setAutoUnlockBiometricFallback(false).bind()
        assertEquals(AutoUnlockMethod.None, states.receive().selected)
        fingerprint.value = enrolled
        val restored = states.receive()
        assertEquals(AutoUnlockMethod.Fido2, restored.selected)
        assertEquals(false, restored.biometricFallback)

        status.value = BiometricStatus.Unavailable
        val unavailable = states.receive()
        assertTrue(unavailable.methods.biometric.enrolled)
        assertNull(unavailable.biometricFallback)
        fingerprint.value = null
        val empty = states.receive()
        assertTrue(empty.methods.available.isEmpty())
        assertEquals(AutoUnlockMethod.None, empty.selected)
    }

    @Test
    fun subscribersShareOneUpstreamAndReopeningReadsCurrentEnrollment() = runTest {
        val get = availability(backgroundScope)
        val picker = get().produceIn(backgroundScope)
        val fallback = get().produceIn(backgroundScope)
        assertEquals(picker.receive(), fallback.receive())
        assertEquals(1, fingerprint.subscriptionCount.value)
        assertEquals(1, status.subscriptionCount.value)
        picker.cancel()
        fallback.cancel()
        runCurrent()
        // The preference flow finishes cancellation on Dispatchers.Default. The
        // sharing coroutine clears its replay only after that upstream stops.
        withContext(Dispatchers.Default) {
            withTimeout(5.seconds) {
                while (get().replayCache.isNotEmpty()) delay(10)
            }
        }
        assertEquals(0, fingerprint.subscriptionCount.value)
        assertEquals(0, status.subscriptionCount.value)
        fingerprint.value = null
        assertTrue(get().first().methods.available.isEmpty())
    }
}
