@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.settings

import com.artemchep.keyguard.common.model.AutoUnlockMethod
import com.artemchep.keyguard.common.model.AutoUnlockSettings
import com.artemchep.keyguard.common.model.BiometricStatus
import com.artemchep.keyguard.common.model.Fingerprint
import com.artemchep.keyguard.common.model.FingerprintBiometric
import com.artemchep.keyguard.common.model.FingerprintFido2
import com.artemchep.keyguard.common.model.FingerprintPassword
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.common.model.MasterPasswordSalt
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.SettingsReadWriteRepository
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.vault.FingerprintReadRepository
import com.artemchep.keyguard.common.usecase.BiometricStatusUseCase
import com.artemchep.keyguard.common.usecase.Fido2UnlockAvailability
import com.artemchep.keyguard.common.usecase.GetUnlockAvailability
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.YubiKeyUnlockAvailability
import com.artemchep.keyguard.common.usecase.impl.GetUnlockAvailabilityImpl
import com.artemchep.keyguard.feature.home.settings.component.settingAutoUnlockFallbackProvider
import com.artemchep.keyguard.feature.home.settings.component.settingAutoUnlockMethodProvider
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.pref_item_auto_unlock_fallback_title
import com.artemchep.keyguard.ui.clickText
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.koin.core.Koin
import org.koin.core.qualifier.named
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AutoUnlockPickerTest {
    @Test
    fun switchAppearsForTheKeyAndKeepsItsValueAcrossMethodChanges() = runBlocking {
        val settings = SettingsRepositoryImpl(JsonKeyValueStore(), Json, Base64ServiceImpl())
        val koin = Koin()
        koin.loadModules(listOf(module {
            single<SettingsReadWriteRepository> { settings }
            single { LeContext() }
            single<WindowCoroutineScope> {
                object : WindowCoroutineScope {
                    override val coroutineContext = Dispatchers.Unconfined
                }
            }
            single<GetUnlockAvailability> {
                GetUnlockAvailabilityImpl(settings, get(), get(), YubiKeyUnlockAvailability { true }, get(), get())
            }
            single<Fido2UnlockAvailability> { Fido2UnlockAvailability { true } }
            single<BiometricStatusUseCase> {
                object : BiometricStatusUseCase {
                    override fun invoke() = flowOf(BiometricStatus.Available { error("unexpected authentication") })
                }
            }
            single<FingerprintReadRepository> {
                object : FingerprintReadRepository {
                    override fun get() = flowOf(
                        Fingerprint(
                            master = FingerprintPassword.Wrapped(
                                MasterKdf.Pbkdf2Legacy, MasterPasswordSalt(byteArrayOf()), byteArrayOf(),
                            ),
                            biometric = FingerprintBiometric(byteArrayOf(), byteArrayOf()),
                            fido2 = FingerprintFido2("", "", "", ""),
                        ),
                    )
                }
            }
        }))
        try {
            val scope = koin.createScope("test", named<AutoUnlockPickerTest>())
            val picker = settingAutoUnlockMethodProvider(scope)
            val fallback = settingAutoUnlockFallbackProvider(scope)
            suspend fun select(method: AutoUnlockMethod) {
                withPicker(assertNotNull(picker.first())) { components ->
                    val action = components.actions.single { it.id == "settings.autoUnlockMethod.${method.key}" }
                    assertNotNull(action.onClick).invoke()
                }
            }
            assertNull(fallback.first())
            select(AutoUnlockMethod.Fido2)
            val toggle = assertNotNull(fallback.first())
            val title = textResource(Res.string.pref_item_auto_unlock_fallback_title, LeContext())
            withScene(toggle.content) { clickText(title) }
            select(AutoUnlockMethod.None)
            assertNull(fallback.first())
            assertEquals(AutoUnlockSettings(AutoUnlockMethod.None, false), settings.getAutoUnlockSettings().first())
            select(AutoUnlockMethod.Fido2)
            assertNotNull(fallback.first())
            assertEquals(AutoUnlockSettings(AutoUnlockMethod.Fido2, false), settings.getAutoUnlockSettings().first())
        } finally {
            koin.close()
        }
    }
}
