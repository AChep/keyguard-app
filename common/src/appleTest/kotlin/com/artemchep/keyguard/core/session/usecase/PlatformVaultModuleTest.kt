package com.artemchep.keyguard.core.session.usecase

import com.artemchep.keyguard.di.VaultSessionScope
import com.artemchep.keyguard.feature.home.vault.apple.AppleVaultListStore
import org.koin.core.Koin
import org.koin.core.qualifier.named
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

class PlatformVaultModuleTest {
    @Test
    fun listsShareAStoreOnlyWithinTheSameUnlockedVault() {
        val koin = Koin().apply {
            loadModules(listOf(PlatformVaultModule().module))
        }
        try {
            val first = koin.createScope("first", named<VaultSessionScope>())
            val second = koin.createScope("second", named<VaultSessionScope>())
            val firstStore = first.get<AppleVaultListStore>()
            val secondStore = second.get<AppleVaultListStore>()
            assertSame(firstStore, first.get<AppleVaultListStore>())
            assertNotSame(firstStore, secondStore)
            first.close()

            // Reuse the ID so a store left in Koin's scoped cache would be returned again.
            val reopened = koin.createScope(first.id, named<VaultSessionScope>())
            assertNotSame(firstStore, reopened.get<AppleVaultListStore>())
            assertSame(secondStore, second.get<AppleVaultListStore>())
        } finally {
            koin.close()
        }
    }
}
