package com.artemchep.keyguard.android

import com.artemchep.keyguard.android.util.AndroidPackageSigningCertificates
import kotlin.test.Test
import kotlin.test.assertEquals

class AndroidCallingAppOriginResolverTest {
    private val original = byteArrayOf(1)
    private val classical = byteArrayOf(2)
    private val postQuantum = byteArrayOf(3)

    // See https://github.com/AChep/keyguard-app/issues/1771
    @Test
    fun `privileged app certificate is the original one after a key rotation`() {
        // Android 17 reports an app with a hybrid signature in this way.
        val certificates = AndroidPackageSigningCertificates(
            current = listOf(postQuantum),
            history = listOf(original, classical, postQuantum),
            hasMultipleSigners = false,
        )
        assertEquals(listOf(original), certificates.privilegedAppCertificates)
    }

    @Test
    fun `privileged app certificates are all of the multiple signers`() {
        val certificates = AndroidPackageSigningCertificates(
            current = listOf(original, classical),
            history = emptyList(),
            hasMultipleSigners = true,
        )
        assertEquals(listOf(original, classical), certificates.privilegedAppCertificates)
    }
}
