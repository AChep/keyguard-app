package com.artemchep.keyguard.android.ipc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AndroidIpcCallerTest {
    @Test
    fun `only a single package matching the Binder uid identifies the caller`() {
        val identity = AndroidIpcPackageIdentity(
            uid = 10001,
            packageName = "example.client",
            appLabel = "Example Client",
            certificateDigests = listOf("signer"),
        )

        fun resolve(
            uid: Int,
            vararg packages: String,
        ) = resolveAndroidIpcCaller(
            uid = uid,
            pid = 4321,
            packagesForUid = { packages },
            resolvePackage = { identity },
        )

        assertNull(resolve(identity.uid, identity.packageName, "example.other"))
        assertNull(resolve(identity.uid + 1, identity.packageName))
        assertEquals(
            AndroidIpcCaller(
                uid = identity.uid,
                pid = 4321,
                packageName = identity.packageName,
                appLabel = identity.appLabel,
                certificateDigests = identity.certificateDigests,
            ),
            resolve(identity.uid, identity.packageName, identity.packageName),
        )
    }
}
