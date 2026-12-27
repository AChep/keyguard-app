package com.artemchep.keyguard.feature.barcodetype

import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import kotlin.test.Test
import kotlin.test.assertEquals

class BarcodeTypeHistoryKeyTest {
    private val cryptoGenerator = CryptoGeneratorJvm()

    @Test
    fun `creates stable md5 key from cipher id and value`() {
        val key = createBarcodeTypeHistoryKey(
            cryptoGenerator = cryptoGenerator,
            cipherLocalId = "cipher-local-id",
            value = "value shown",
        )

        assertEquals("b833bea1888a5cc7678605ee7236dd80", key)
    }
}
