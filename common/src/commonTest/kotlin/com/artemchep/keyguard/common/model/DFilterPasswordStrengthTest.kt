package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class DFilterPasswordStrengthTest {
    private val weak = PasswordStrength(
        crackTimeSeconds = 1L,
        version = 1L,
    )

    private val pin = createSecret(
        id = "pin",
        login = DSecret.Login(
            password = "1234",
            passwordStrength = weak,
        ),
    )

    private val password = createSecret(
        id = "password",
        login = DSecret.Login(
            password = "hunter2",
            passwordStrength = weak,
        ),
    )

    private val strong = createSecret(
        id = "strong",
        login = DSecret.Login(
            password = "5678",
            passwordStrength = PasswordStrength(
                crackTimeSeconds = 1L,
                score = PasswordStrength.Score.Strong,
                version = 1L,
            ),
        ),
    )

    private val ciphers = listOf(pin, password, strong)

    private suspend fun weakPredicate(checkPinPasswords: Boolean) =
        DFilter.ByPasswordStrength(PasswordStrength.Score.Weak)
            .prepare(
                context = testCipherFilterContext(
                    getCheckPinPasswords = TestGetCheckPinPasswords(checkPinPasswords),
                ),
                ciphers = ciphers,
            )

    @Test
    fun `strength filter matches PINs when PINs are checked`() = runTest {
        val predicate = weakPredicate(checkPinPasswords = true)

        assertTrue(predicate(pin))
        assertTrue(predicate(password))
        assertFalse(predicate(strong))
    }

    @Test
    fun `strength filter leaves out PINs when PINs are not checked`() = runTest {
        val predicate = weakPredicate(checkPinPasswords = false)

        assertFalse(predicate(pin))
        assertTrue(predicate(password))
        assertFalse(predicate(strong))
    }
}
