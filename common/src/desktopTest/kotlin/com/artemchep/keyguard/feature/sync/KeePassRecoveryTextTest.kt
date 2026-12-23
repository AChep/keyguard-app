package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.feature.auth.keepass.keyFileTooLargeMessage
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.usecase.MAX_RECOVERY_KEY_FILE_BYTES
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.keepass_access_select
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class KeePassRecoveryTextTest {
    @Test
    fun `recovery identifies the database separately from the key file limit`() = runTest {
        val translator = TranslatorScope.of(LeContext())
        assertEquals(
            "Select Personal.kdbx again to give Keyguard read and write access.",
            translator.translate(Res.string.keepass_access_select, "Personal.kdbx"),
        )
        val limit = humanReadableByteCountBin(MAX_RECOVERY_KEY_FILE_BYTES)
        assertEquals("Choose a key file no larger than $limit.", translator.keyFileTooLargeMessage())
    }
}
