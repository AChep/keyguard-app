package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.usecase.ChangeCipherPasswordByIdImpl
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.history.CountingDriver
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What the device works out after a save, a password's strength, is written with the statements
 * the save read: a save of many rows reads them once.
 */
class NativeWorkedOutLoadsTest {
    @Test
    fun `a save of many passwords and their strength reads the statements once`() = runBlocking {
        val driver = CountingDriver(openDriver())
        val harness = NativeCommandsHarness(newTestNativeAccount(driver = driver))
        val rows = (1..20).map { harness.add(loginRow("Login $it")) }
        val passwords = rows.associate { it.cipherId to "changed ${it.cipherId}" }
        val before = driver.statementLoads.get()
        ChangeCipherPasswordByIdImpl(harness.modifyCipherById, UploadTestPasswordStrength)(passwords).bind()
        val loads = driver.statementLoads.get() - before
        passwords.forEach { (cipherId, password) ->
            val login = harness.stored(cipherId).login
            assertEquals(password, login?.password)
            assertEquals(password, login?.passwordStrength?.password, "Worked out after the save.")
        }
        harness.account.checkAgainstRebuild(harness.account.now)
        assertEquals(1L, loads, "Loads of a save of ${rows.size} rows with their strength.")
    }
}
