package com.artemchep.keyguard.feature.datasafety

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.usecase.impl.GenerateMasterSaltUseCaseImpl
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.test.TestCryptoGenerator
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DataSafetyCatalogTest {
    private val android = Platform.Mobile.Android(isChromebook = false, isWatch = false, sdk = 35)

    private val platforms = listOf(
        android,
        Platform.Mobile.Ios.Native,
        Platform.Desktop.MacOS.Native(majorVersion = 26),
        Platform.Desktop.MacOS.Jvm(majorVersion = 26),
        Platform.Desktop.Linux.native,
        Platform.Desktop.Windows,
    )

    @Test
    fun `settings encryption reflects each storage backend`() {
        platforms.forEach { platform ->
            val encryption = catalog(platform).filterIsInstance<DataSafetyItem.Row>()
                .single { it.key == "local.settings.encryption" }.value
            assertEquals(if (platform == android) "AES" else "none", encryption, platform.toString())
        }
    }

    @Test
    fun `vault description includes the wrapped key legacy KDF support and the sizes in bits`() = runTest {
        val crypto = object : TestCryptoGenerator() {
            override fun seed(length: Int): ByteArray = ByteArray(length)
        }
        val salt = GenerateMasterSaltUseCaseImpl(crypto)().bind()
        platforms.forEach { platform ->
            val items = catalog(platform)
            val rows = items.filterIsInstance<DataSafetyItem.Row>().associateBy { it.key }
            assertEquals(
                (salt.byteArray.size * Byte.SIZE_BITS).toString(),
                rows.getValue("local.vault.algorithm.salt").value,
            )
            assertEquals("256", rows.getValue("local.vault.algorithm.key").value)
            assertTrue("local.vault.algorithm.kek" in rows)
            assertTrue("local.vault.algorithm.legacy.hash" in rows)
            assertTrue("local.vault.algorithm.legacy.key" in rows)
            assertTrue(items.filterIsInstance<DataSafetyItem.Text>().any { it.text == "KDF versions" })
            assertEquals(items.size, items.map { it.key }.toSet().size, platform.toString())
        }
    }

    @Test
    fun `learn more is absent on platforms without a browser`() {
        val watch = Platform.Mobile.Android(isChromebook = false, isWatch = true, sdk = 35)
        assertFalse(catalog(watch).any { it is DataSafetyItem.LearnMore })
        assertTrue(catalog(Platform.Mobile.Ios.Native).any { it is DataSafetyItem.LearnMore })
    }

    private fun catalog(platform: Platform) = dataSafetyCatalog(
        platform = platform,
        text = { resource ->
            when (resource) {
                Res.string.encryption_algorithm_256bit_aes -> "AES"
                Res.string.none -> "none"
                Res.string.datasafety_local_kdf_versions_note -> "KDF versions"
                else -> "localized text"
            }
        },
        format = { _, argument -> argument.toString() },
    )
}
