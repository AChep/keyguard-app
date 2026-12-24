package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.CheckPasswordSetLeakRequest
import com.artemchep.keyguard.common.model.PasswordPwnage
import com.artemchep.keyguard.common.service.hibp.passwords.PasswordPwnageRepository
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.TestGetCheckPwnedPasswords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class CheckPasswordSetLeakImplTest {
    private val passwords = setOf("1234", "123456789012", "12 34", "password")

    @Test
    fun `pin passwords never reach the repository when pins are not checked`() = runTest {
        val repository = RecordingPasswordPwnageRepository()
        val check = leakCheck(checkPins = false, repository = repository)

        val result = check(CheckPasswordSetLeakRequest(passwords)).bind()

        assertEquals(listOf(setOf("12 34", "password")), repository.requests)
        assertEquals(setOf("12 34", "password"), result.keys)
    }

    @Test
    fun `all passwords reach the repository when pins are checked`() = runTest {
        val repository = RecordingPasswordPwnageRepository()
        val check = leakCheck(checkPins = true, repository = repository)

        val result = check(CheckPasswordSetLeakRequest(passwords)).bind()

        assertEquals(listOf(passwords), repository.requests)
        assertEquals(passwords, result.keys)
    }
}

private fun leakCheck(
    checkPins: Boolean,
    repository: PasswordPwnageRepository,
) = CheckPasswordSetLeakImpl(
    passwordPwnageRepository = repository,
    getCheckPwnedPasswords = TestGetCheckPwnedPasswords,
    getCheckPinPasswords = TestGetCheckPinPasswords(checkPins),
)

private class RecordingPasswordPwnageRepository : PasswordPwnageRepository {
    val requests = mutableListOf<Set<String>>()

    override fun checkOne(
        password: String,
        cache: Boolean,
    ): IO<PasswordPwnage> = error("checkOne must not be invoked")

    override fun checkMany(
        passwords: Set<String>,
        cache: Boolean,
    ): IO<Map<String, PasswordPwnage?>> {
        requests += passwords
        return io(passwords.associateWith { PasswordPwnage(occurrences = 1) })
    }
}
