package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bindBlocking
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.common.model.GeneratedGpgKey
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.GpgKeyConfig
import com.artemchep.keyguard.common.model.PasswordGeneratorConfig
import com.artemchep.keyguard.common.service.crypto.GpgKeyGenerator
import com.artemchep.keyguard.test.TestCryptoGenerator
import com.artemchep.keyguard.test.TestKeyPairGenerator
import com.artemchep.keyguard.common.usecase.GetPassphrase
import com.artemchep.keyguard.common.usecase.GetPinCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class GetPasswordImplTest {
    @Test
    fun `password generator uses bounded random for required category characters`() {
        val cryptoGenerator = IntMinPasswordCryptoGenerator()
        val useCase = GetPasswordImpl(
            cryptoGenerator = cryptoGenerator,
            keyPairGenerator = TestKeyPairGenerator(),
            gpgKeyGenerator = UnusedGpgKeyGenerator,
            getPassphrase = UnusedGetPassphrase,
            getPinCode = UnusedGetPinCode,
        )

        val result = useCase(
            context = GeneratorContext(host = null),
            config = PasswordGeneratorConfig.Password(
                length = 1,
                uppercaseChars = listOf('A', 'B', 'C'),
                lowercaseChars = emptyList(),
                numberChars = emptyList(),
                symbolChars = emptyList(),
                uppercaseMin = 1,
                lowercaseMin = 0,
                numbersMin = 0,
                symbolsMin = 0,
            ),
        ).bindBlocking()

        val value = assertIs<GetPasswordResult.Value>(result)
        assertEquals("A", value.value)
        assertEquals(0, cryptoGenerator.randomCalls)
        assertEquals(1, cryptoGenerator.randomRangeCalls.size)
        assertEquals(0..2, cryptoGenerator.randomRangeCalls.single())
    }
}

private class IntMinPasswordCryptoGenerator : TestCryptoGenerator() {
    var randomCalls: Int = 0
        private set

    val randomRangeCalls = mutableListOf<IntRange>()

    override fun random(): Int {
        randomCalls += 1
        return Int.MIN_VALUE
    }

    override fun random(range: IntRange): Int {
        randomRangeCalls += range
        return range.first
    }
}

private object UnusedGpgKeyGenerator : GpgKeyGenerator {
    override fun generate(
        config: GpgKeyConfig,
    ): GeneratedGpgKey = error("unused")
}

private object UnusedGetPassphrase : GetPassphrase {
    override fun invoke(
        config: PasswordGeneratorConfig.Passphrase,
    ): IO<String> = error("unused")
}

private object UnusedGetPinCode : GetPinCode {
    override fun invoke(
        config: PasswordGeneratorConfig.PinCode,
    ): IO<String> = error("unused")
}
