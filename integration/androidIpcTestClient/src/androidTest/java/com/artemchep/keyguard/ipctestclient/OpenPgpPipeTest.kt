package com.artemchep.keyguard.ipctestclient

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.artemchep.keyguard.ipctestclient.ipc.OpenPgpOperation
import com.artemchep.keyguard.ipctestclient.ipc.OpenPgpRequestSpec
import com.artemchep.keyguard.ipctestclient.support.KeyguardProviderRule
import com.artemchep.keyguard.ipctestclient.support.assertOpenPgpError
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.openintents.openpgp.OpenPgpError

/**
 * The streams an action needs, and the ownership of an output pipe.
 *
 * Pipes are keyed by (uid, pid, pipe id), so a pipe id is never a capability
 * another caller can use. Like the other rejection paths, none of this needs a
 * registration or a key.
 */
@RunWith(AndroidJUnit4::class)
class OpenPgpPipeTest {
    @get:Rule
    val provider = KeyguardProviderRule()

    @Test
    fun anActionThatStreamsOutputRejectsPipeIdZero() {
        provider
            .openPgpRunner()
            .runOnce(
                OpenPgpRequestSpec(
                    operation = OpenPgpOperation.GET_KEY,
                    keyId = SOME_KEY_ID,
                    omitOutputPipe = true,
                ),
            )
            .assertOpenPgpError(
                errorId = OpenPgpError.GENERIC_ERROR,
                messageContains = "requires a valid output pipe",
            )
    }

    @Test
    fun anActionThatStreamsNothingRejectsAPipeItDoesNotOwn() {
        provider
            .openPgpRunner()
            .runOnce(
                OpenPgpRequestSpec(
                    operation = OpenPgpOperation.CHECK_PERMISSION,
                    outputPipeIdOverride = NEVER_CREATED_PIPE_ID,
                ),
            )
            .assertOpenPgpError(
                errorId = OpenPgpError.GENERIC_ERROR,
                messageContains = "not owned by this caller or has expired",
            )
    }

    @Test
    fun anActionThatReadsAStreamRejectsAMissingOne() {
        provider
            .openPgpRunner()
            .runOnce(
                OpenPgpRequestSpec(
                    operation = OpenPgpOperation.DETACHED_SIGN,
                    omitInput = true,
                ),
            )
            .assertOpenPgpError(
                errorId = OpenPgpError.GENERIC_ERROR,
                messageContains = "requires a fresh input stream",
            )
    }

    private companion object {
        const val NEVER_CREATED_PIPE_ID = 987_654
        const val SOME_KEY_ID = 0x0123_4567_89AB_CDEFL
    }
}
