package com.artemchep.keyguard.feature.yubikey

import com.artemchep.keyguard.common.exception.YubiKeyAuthCanceledException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.usecase.EnableYubiKeyUnlock
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.util.yubikey.YubiKeyException
import com.artemchep.keyguard.util.yubikey.YubiKeyFailure
import com.artemchep.keyguard.util.yubikey.YubiKeyOperation.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YubiKeyErrorsTest {
    @Test
    fun inspectionProvisioningAndVerificationHaveDifferentTitles() {
        val titles = Kind.entries.map { operation ->
            val error = YubiKeyException(YubiKeyFailure.IO).asYubiKeyAppException(operation)
            assertIs<YubiKeyDeviceException>(error).title
        }
        assertEquals(
            listOf(
                Res.string.yubikey_error_inspect,
                Res.string.yubikey_error_challenge,
                Res.string.yubikey_error_provision,
            ).map { TextHolder.Res(it) },
            titles,
        )
    }

    @Test
    fun onlyDeniedLinuxAccessSuggestsUdevRules() {
        val denied = YubiKeyFailure.PERMISSION_DENIED
        val linux = Platform.Desktop.Linux.native
        val rules = TextHolder.Res(Res.string.yubikey_error_permission_linux)
        assertEquals(rules, YubiKeyDeviceException(denied, Kind.Inspect, linux).text)
        assertNotEquals(rules, YubiKeyDeviceException(denied, Kind.Inspect, Platform.Desktop.Windows).text)
        val otherErrors = listOf(
            YubiKeyFailure.OPEN_FAILED, YubiKeyFailure.IO, YubiKeyFailure.PROTOCOL,
            YubiKeyFailure.TIMEOUT, YubiKeyFailure.NO_DEVICE, YubiKeyFailure.INTERNAL,
        ).map { YubiKeyDeviceException(it, Kind.Inspect, linux).text }
        assertTrue(rules !in otherErrors)
        assertEquals(otherErrors.size, otherErrors.distinct().size)
    }

    @Test
    fun provisioningRejectionDoesNotAssumeTheWriteFailed() {
        val error = YubiKeyException(YubiKeyFailure.REJECTED)
        val write = assertIs<YubiKeyDeviceException>(error.asYubiKeyAppException(Kind.Provision))
        val challenge = assertIs<YubiKeyDeviceException>(error.asYubiKeyAppException(Kind.ChallengeResponse))
        assertEquals(TextHolder.Res(Res.string.yubikey_error_provision_rejected), write.text)
        assertEquals(TextHolder.Res(Res.string.yubikey_error_rejected), challenge.text)
    }

    @Test
    fun unconfiguredSlotRecoveryDependsOnWhetherTheUserCanPickASlot() {
        val error = YubiKeyDeviceException(YubiKeyFailure.NOT_CONFIGURED, Kind.ChallengeResponse)
        assertEquals(TextHolder.Res(Res.string.yubikey_unlock_error_unconfigured), error.text)
        val setup = assertNotNull(YubiKeyEnrollmentError.from(error, Kind.ChallengeResponse, 1))
        assertEquals(TextHolder.Res(Res.string.yubikey_error_unconfigured), setup.text)
        assertTrue(setup.retryWithExistingSlot)
    }

    @Test
    fun uncertainWriteRequiresInspectionAndNewConfirmation() {
        for (failure in listOf(YubiKeyFailure.REJECTED, YubiKeyFailure.TIMEOUT, YubiKeyFailure.IO)) {
            val error = YubiKeyDeviceException(failure, Kind.Provision)
            val setup = assertNotNull(YubiKeyEnrollmentError.from(error, Kind.Provision, 2))
            assertFalse(setup.retryWithExistingSlot)
        }
    }

    @Test
    fun saveFailureRetriesWithoutProgrammingOrCopyingRepositoryErrors() = runTest {
        val enable = fakeEnable { error("private repository path") }
        for (provisioned in listOf(true, false)) {
            val setup = assertNotNull(enable.saveEnrollment(2, ByteArray(32), ByteArray(20), provisioned))
            assertEquals(TextHolder.Res(Res.string.yubikey_error_save), setup.title)
            val message = if (provisioned) {
                Res.string.yubikey_error_save_after_write
            } else {
                Res.string.yubikey_error_save_text
            }
            assertEquals(TextHolder.Res(message), setup.text)
            assertEquals(2, setup.slot)
            assertTrue(setup.retryWithExistingSlot)
            assertTrue(setup.details.startsWith("Error: SAVE_FAILED\nOperation: Save\n"))
            assertFalse("private" in setup.details)
        }
    }

    @Test
    fun savingPropagatesCancellationAndDoesNotReportSuccessAsAnError() = runTest {
        val success = fakeEnable {}
        assertNull(success.saveEnrollment(1, ByteArray(32), ByteArray(20), true))
        val canceled = fakeEnable { throw CancellationException() }
        assertFailsWith<CancellationException> {
            canceled.saveEnrollment(1, ByteArray(32), ByteArray(20), true)
        }
    }

    private fun fakeEnable(save: IO<Unit>) = object : EnableYubiKeyUnlock {
        override fun invoke(slot: Int, challenge: ByteArray, response: ByteArray) = save
    }

    @Test
    fun canceledInspectionNeverOpensAnErrorDialog() {
        val error = YubiKeyException(YubiKeyFailure.CANCELED).asYubiKeyAppException(Kind.Inspect)
        assertIs<YubiKeyAuthCanceledException>(error)
        assertNull(YubiKeyEnrollmentError.from(error, Kind.Inspect, 1))
        val canceled = CancellationException().asYubiKeyAppException(Kind.Inspect)
        assertNull(YubiKeyEnrollmentError.from(canceled, Kind.Inspect, 1))
    }

    @Test
    fun diagnosticsOnlyContainSafeFields() {
        val cause = IllegalStateException("private device information")
        val error = YubiKeyException(YubiKeyFailure.IO, cause).asYubiKeyAppException(Kind.Provision)
        val result = assertNotNull(
            YubiKeyEnrollmentError.from(error, Kind.Provision, 2, Platform.Desktop.Linux(isFlatpak = true)),
        )
        val lines = result.details.lines()
        assertEquals(
            listOf("Error: IO", "Operation: Provision", "Slot: 2", "Platform: Linux (Flatpak)"),
            lines.dropLast(1),
        )
        assertTrue(lines.last().startsWith("Version: "))
        assertTrue("private" !in result.details)
    }
}
