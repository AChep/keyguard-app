package com.artemchep.keyguard.core.session.usecase

import androidx.biometric.BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE
import androidx.biometric.BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED
import androidx.biometric.BiometricManager.BIOMETRIC_SUCCESS
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class BiometricAuthenticateCodeFlowTest {
    private class Fixture(
        private val codes: List<Int>,
    ) {
        var checks = 0
            private set

        val resumes = MutableSharedFlow<Unit>()

        fun canAuthenticate(): Int = codes[checks++]
    }

    private fun TestScope.collect(
        fixture: Fixture,
    ): MutableList<Int> {
        val emitted = mutableListOf<Int>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            biometricAuthenticateCodeFlow(
                canAuthenticate = fixture::canAuthenticate,
                resumeEvents = fixture.resumes,
            ).toList(emitted)
        }
        return emitted
    }

    private suspend fun TestScope.resume(fixture: Fixture) {
        fixture.resumes.emit(Unit)
        runCurrent()
    }

    @Test
    fun `stops after an immediate success`() = runTest {
        val fixture = Fixture(listOf(BIOMETRIC_SUCCESS))
        val emitted = collect(fixture)
        resume(fixture)

        assertEquals(listOf(BIOMETRIC_SUCCESS), emitted)
        assertEquals(1, fixture.checks)
    }

    @Test
    fun `checks on each resume until a failure clears`() = runTest {
        val fixture = Fixture(
            listOf(
                BIOMETRIC_ERROR_HW_UNAVAILABLE,
                BIOMETRIC_ERROR_NONE_ENROLLED,
                BIOMETRIC_ERROR_NONE_ENROLLED,
                BIOMETRIC_SUCCESS,
            ),
        )
        val emitted = collect(fixture)
        assertEquals(1, fixture.checks)

        repeat(4) { resume(fixture) }
        assertEquals(4, fixture.checks)
        assertEquals(
            listOf(
                BIOMETRIC_ERROR_HW_UNAVAILABLE,
                BIOMETRIC_ERROR_NONE_ENROLLED,
                BIOMETRIC_SUCCESS,
            ),
            emitted,
        )
    }
}
