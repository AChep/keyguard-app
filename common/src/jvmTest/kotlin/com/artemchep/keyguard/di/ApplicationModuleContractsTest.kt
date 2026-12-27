package com.artemchep.keyguard.di

import com.artemchep.keyguard.common.model.MasterKdfVersion
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsService
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsServiceHost
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsServiceImpl
import com.artemchep.keyguard.common.service.relays.EmailRelayRegistry
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.vault.SessionReadRepository
import com.artemchep.keyguard.common.service.vault.SessionReadWriteRepository
import com.artemchep.keyguard.common.service.vault.impl.SessionRepositoryImpl
import com.artemchep.keyguard.common.usecase.MessageHub
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.usecase.impl.MessageHubImpl
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import org.koin.core.Koin
import org.koin.dsl.module

/** Runtime contracts for selected services; application roots validate the complete platform graphs. */
class ApplicationModuleContractsTest {
    @Test
    fun `vault window work is isolated from the application and other unlocks`() {
        val rootJob = SupervisorJob()
        val rootWindow = object : WindowCoroutineScope {
            override val coroutineContext = rootJob
        }
        val koin = Koin()
        koin.loadModules(
            listOf(
                VaultOperationsModule().module,
                module {
                    single<WindowCoroutineScope> { rootWindow }
                    single<ShowMessage> { MessageHubImpl() }
                },
            ),
        )
        try {
            val factory = KoinVaultSessionFactory(koin)
            val masterKey = MasterKey(MasterKdfVersion.V1, byteArrayOf(1))
            val first = factory.create(masterKey)
            val second = factory.create(masterKey)
            val firstWindow = checkNotNull(first.resolve { get<WindowCoroutineScope>() })
            val secondWindow = checkNotNull(second.resolve { get<WindowCoroutineScope>() })

            assertNotSame(rootWindow, firstWindow)
            assertNotSame(firstWindow, secondWindow)
            first.close()
            assertFalse(firstWindow.coroutineContext[Job]!!.isActive)
            assertTrue(secondWindow.coroutineContext[Job]!!.isActive)
            assertTrue(rootJob.isActive)
            assertSame(rootWindow, koin.get<WindowCoroutineScope>())
        } finally {
            koin.close()
            rootJob.cancel()
        }
    }

    @Test
    fun `repository and UI interfaces share their implementation instance`() {
        val koin = Koin()
        koin.loadModules(
            listOf(
                ApplicationAuthenticationModule().module,
                ApplicationUiModule().module,
                module { single<CryptoGenerator> { TestCryptoGenerator() } },
            ),
        )
        try {
            val sessionRepository = koin.get<SessionRepositoryImpl>()
            assertSame(sessionRepository, koin.get<SessionReadRepository>())
            assertSame(sessionRepository, koin.get<SessionReadWriteRepository>())
            assertSame(sessionRepository, koin.get<SessionReadRepository>())

            val messageHub = koin.get<MessageHubImpl>()
            assertSame(messageHub, koin.get<MessageHub>())
            assertSame(messageHub, koin.get<ShowMessage>())

            val keyboardShortcuts = koin.get<KeyboardShortcutsServiceImpl>()
            assertSame(keyboardShortcuts, koin.get<KeyboardShortcutsService>())
            assertSame(keyboardShortcuts, koin.get<KeyboardShortcutsServiceHost>())
        } finally {
            koin.close()
        }
    }

    @Test
    fun `relay types stay the ones that saved relays are found by`() {
        val httpClient = HttpClient(MockEngine { error("Resolving relay providers must not make requests") })
        val koin = Koin()
        koin.loadModules(
            listOf(
                ApplicationGeneratorsModule().module,
                module {
                    single { httpClient }
                    single<Base64Service> { Base64ServiceImpl() }
                    single<CryptoGenerator> { TestCryptoGenerator() }
                },
            ),
        )
        try {
            val relays = koin.get<EmailRelayRegistry>()
            assertEquals(EXPECTED_RELAY_TYPES, relays.values.map { it.type })
            assertSame(relays, koin.get<EmailRelayRegistry>())
        } finally {
            koin.close()
            httpClient.close()
        }
    }

    private companion object {
        val EXPECTED_RELAY_TYPES = listOf(
            "AnonAddy",
            "CloudflareEmailRouting",
            "DuckDuckGo",
            "Fastmail",
            "FirefoxRelay",
            "ForwardEmail",
            "ImprovMX",
            "Mailcow",
            "Migadu",
            "SimpleLogin",
            "Stalwart",
        )
    }
}
