package com.artemchep.keyguard.common.service.http

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import platform.Foundation.NSURLSessionConfiguration
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class StorageHttpClientAppleTest {
    @Test
    fun `storage responses are not stored in a URL cache`() {
        val appHttpClient = HttpClient(Darwin)
        val storageHttpClient = createStorageHttpClient(appHttpClient)
        try {
            val configuration = NSURLSessionConfiguration.defaultSessionConfiguration()
            assertNotNull(configuration.URLCache)

            @Suppress("DEPRECATION")
            (storageHttpClient.engine.config as DarwinClientEngineConfig).sessionConfig(configuration)

            assertNull(configuration.URLCache)
        } finally {
            storageHttpClient.close()
            appHttpClient.close()
        }
    }
}
