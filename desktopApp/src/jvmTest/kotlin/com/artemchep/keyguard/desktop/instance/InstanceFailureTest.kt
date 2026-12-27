package com.artemchep.keyguard.desktop.instance

import com.artemchep.keyguard.util.instance.InstanceException
import com.artemchep.keyguard.util.instance.InstanceFailureKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class InstanceFailureTest {
    @Test
    fun visibleDetailsPreserveSafeNativeFieldsWithoutLeakingExceptionCauses() {
        val diagnostic = "kind=Io operation=accept_activation_client io_kind=TooManyOpenFiles os_code=24"
        val failure = InstanceException(
            kind = InstanceFailureKind.IO,
            cause = IllegalStateException("/private/user/path token=secret"),
            diagnostic = diagnostic,
        )
        assertEquals(diagnostic, instanceFailureDetails(failure))
        assertEquals("kind=PERMISSION", instanceFailureDetails(InstanceException(InstanceFailureKind.PERMISSION)))
        val unexpected = instanceFailureDetails(IllegalStateException("/private/user/path token=secret"))
        assertFalse(unexpected.contains("private"))
        assertFalse(unexpected.contains("secret"))
    }
}
