package com.artemchep.keyguard.provider.nativeaccount.people

import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.nativeaccount.codec.VaultFingerprint
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * The fingerprint of a native account's vault: one for every device of every person of the
 * account, another for another account, and none where the account is not here.
 */
class NativeVaultFingerprintsTest {
    private fun SyncDevice.fingerprint(): NativeVaultFingerprint? = runBlocking {
        withTimeout(30.seconds) {
            NativeVaultFingerprints(manager, testNativeCrypto).fingerprint(accountId).first()
        }
    }

    @Test
    fun `the devices of one person show one fingerprint, of six groups of five digits`() {
        val a = firstDevice("A")
        val b = pairDevice(a, "B")
        val fingerprint = assertNotNull(a.fingerprint())
        assertEquals(fingerprint, b.fingerprint())
        assertEquals(6, fingerprint.groups.size)
        assertTrue(fingerprint.groups.all { it.length == 5 && it.all(Char::isDigit) }, "${fingerprint.groups}")
        // Verify the displayed digits against the full hash.
        assertEquals(VaultFingerprint.groupsOf(fingerprint.hash.hexToByteArray()), fingerprint.groups)
    }

    @Test
    fun `the host and a guest show one fingerprint, and another account another`() {
        val share = smallShare()
        val host = assertNotNull(share.host.fingerprint())
        assertEquals(host, share.ann.fingerprint())

        val other = assertNotNull(firstDevice("X").fingerprint())
        assertNotEquals(host, other)
        assertNotEquals(host.groups, other.groups)
    }

    @Test
    fun `an account that is not here has no fingerprint`() = runBlocking {
        val a = firstDevice("A")
        val fingerprints = NativeVaultFingerprints(a.manager, testNativeCrypto)
        assertNull(withTimeout(30.seconds) { fingerprints.fingerprint("no such account").first() })
    }
}
