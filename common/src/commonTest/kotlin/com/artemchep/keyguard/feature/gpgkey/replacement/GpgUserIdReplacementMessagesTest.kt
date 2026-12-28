package com.artemchep.keyguard.feature.gpgkey.replacement

import com.artemchep.keyguard.common.service.crypto.GpgUserIdMutationError as ReplacementFailure
import com.artemchep.keyguard.feature.gpgkey.RecordingGpgTranslator
import com.artemchep.keyguard.nativecrypto.OPEN_PGP_MAX_USER_ID_UTF8_BYTES
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.gpg_user_id_replacement_invalid_message_with_limit
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class GpgUserIdReplacementMessagesTest {
    @Test
    fun `invalid user id message receives the validator byte limit`() = runTest {
        val translator = RecordingGpgTranslator()
        translator.translateGpgUserIdReplacementMessage(
            gpgUserIdReplacementFailureMessage(ReplacementFailure.InvalidNewUserId),
        )
        val expected = Res.string.gpg_user_id_replacement_invalid_message_with_limit to
            listOf<Any>(OPEN_PGP_MAX_USER_ID_UTF8_BYTES)
        assertEquals(expected, translator.calls.single())
    }
}
