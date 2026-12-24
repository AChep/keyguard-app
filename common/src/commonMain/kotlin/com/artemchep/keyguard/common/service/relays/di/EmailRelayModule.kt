package com.artemchep.keyguard.common.service.relays.di

import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.relays.EmailRelayRegistry
import com.artemchep.keyguard.common.service.relays.api.anonaddy.AnonAddyEmailRelay
import com.artemchep.keyguard.common.service.relays.api.cloudflare.CloudflareEmailRelay
import com.artemchep.keyguard.common.service.relays.api.duckduckgo.DuckDuckGoEmailRelay
import com.artemchep.keyguard.common.service.relays.api.fastmail.FastmailEmailRelay
import com.artemchep.keyguard.common.service.relays.api.firefoxrelay.FirefoxRelayEmailRelay
import com.artemchep.keyguard.common.service.relays.api.forwardemail.ForwardEmailEmailRelay
import com.artemchep.keyguard.common.service.relays.api.improvmx.ImprovMxEmailRelay
import com.artemchep.keyguard.common.service.relays.api.mailcow.MailcowEmailRelay
import com.artemchep.keyguard.common.service.relays.api.migadu.MigaduEmailRelay
import com.artemchep.keyguard.common.service.relays.api.simplelogin.SimpleLoginEmailRelay
import com.artemchep.keyguard.common.service.relays.api.stalwart.StalwartEmailRelay
import com.artemchep.keyguard.common.service.text.Base64Service
import io.ktor.client.HttpClient
import org.koin.dsl.module

class EmailRelayModule {
    val module = module {
        single { emailRelayRegistry(get(), get(), get()) }
    }
}

/** The browser uses the same providers with a client that cannot replay a creation request. */
internal fun emailRelayRegistry(
    client: HttpClient,
    base64: Base64Service,
    crypto: CryptoGenerator,
): EmailRelayRegistry = EmailRelayRegistry(
    listOf(
        AnonAddyEmailRelay(client),
        CloudflareEmailRelay(client, crypto),
        DuckDuckGoEmailRelay(client),
        FastmailEmailRelay(client),
        FirefoxRelayEmailRelay(client),
        ForwardEmailEmailRelay(base64, client),
        ImprovMxEmailRelay(base64, client, crypto),
        MailcowEmailRelay(client, crypto),
        MigaduEmailRelay(base64, client, crypto),
        SimpleLoginEmailRelay(client),
        StalwartEmailRelay(client),
    ),
)
