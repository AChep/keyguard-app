package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NativeKeptPayloadTest {
    private class RecordingCrypto : NativeAccountCrypto by testNativeCrypto {
        val derived = mutableListOf<ByteArray>()
        var opens = 0
        var cancelAt = 0

        override fun hkdfSha256(
            key: ByteArray,
            salt: ByteArray,
            info: ByteArray,
            size: Int,
        ): ByteArray {
            if (derived.size % 2 == 0) assertWiped()
            return testNativeCrypto.hkdfSha256(key, salt, info, size).also { derived += it }
        }

        override fun xChaCha20Poly1305Open(
            key: ByteArray,
            nonce: ByteArray,
            associatedData: ByteArray,
            ciphertext: ByteArray,
        ): ByteArray? {
            if (++opens == cancelAt) throw CancellationException()
            return testNativeCrypto.xChaCha20Poly1305Open(key, nonce, associatedData, ciphertext)
        }

        fun assertWiped() = assertTrue(derived.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test
    fun liveBatchesReuseOneKeyPairAndWipeItOnCancellationAndRotation() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val guest = inviteGuest(host, "Guest")
        val grant = host.hostGrant(family, guest.person, GrantLevel.View)
        val note = noteRow("Before", notes = "Unchanged")
        host.saved(NativeChange.NewItem(note, family.toString()))
        val first = host.entriesOf(family, note.cipherId).single()
        host.hostRemove(RemovalTarget.Revoke(grant))
        host.saved(NativeChange.Parts(note.cipherId, listOf(NativePartChange.Set("/name", text("After")))))
        val next = (host.entriesOf(family, note.cipherId) - first).single()
        val crypto = RecordingCrypto()
        val store = NativeAccountStore(host.database, host.token, Primitives(crypto))
        store.withEntryKeys {
            repeat(3) { checkNotNull(store.payloadValues(first)) }
            assertEquals(2, crypto.derived.size)
            checkNotNull(store.payloadValues(next))
            assertEquals(4, crypto.derived.size)
        }
        crypto.assertWiped()
        crypto.cancelAt = crypto.opens + 2
        assertFailsWith<CancellationException> {
            store.withEntryKeys { repeat(2) { checkNotNull(store.payloadValues(next)) } }
        }
        assertEquals(6, crypto.derived.size)
        crypto.assertWiped()
        store.withEntryKeys { checkNotNull(store.payloadValues(next)) }
        assertEquals(8, crypto.derived.size)
        crypto.assertWiped()
    }

    @Test
    fun matchingWinnersShareKeysOnlyWithinTheItemAndWipeThemOnCancellation() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val note = noteRow("Before", notes = "Unchanged")
        host.saved(NativeChange.NewItem(note, family.toString()))
        host.saved(NativeChange.Parts(note.cipherId, listOf(NativePartChange.Set("/name", text("After")))))
        val winners = host.entriesOf(family, note.cipherId)
        assertEquals(2, winners.size)
        val expected = winners.associateWith { checkNotNull(host.store().keptPayloadValues(it, family)) }
        val crypto = RecordingCrypto()
        val store = NativeAccountStore(host.database, host.token, Primitives(crypto))
        assertEquals(expected, store.smallKeptValues(family, winners))
        assertEquals(2, crypto.derived.size)
        assertEquals(2, crypto.opens)
        crypto.assertWiped()

        crypto.cancelAt = 4
        assertFailsWith<CancellationException> { store.smallKeptValues(family, winners) }
        assertEquals(4, crypto.derived.size)
        crypto.assertWiped()
        assertEquals(expected, store.smallKeptValues(family, winners))
        assertEquals(6, crypto.derived.size)
        crypto.assertWiped()
    }

    @Test
    fun rotatingTheCollectionKeyBetweenWinnersKeepsBothValuesReadable() {
        val host = shareableHost()
        val family = host.hostCreate("Family")
        val guest = inviteGuest(host, "Guest")
        val grant = host.hostGrant(family, guest.person, GrantLevel.View)
        val note = noteRow("Original", notes = "First")
        host.saved(NativeChange.NewItem(note, family.toString()))
        val original = host.entriesOf(family, note.cipherId).single()
        host.hostRemove(RemovalTarget.Revoke(grant))
        host.saved(NativeChange.Parts(note.cipherId, listOf(NativePartChange.Set("/name", text("New")))))
        val winners = host.entriesOf(family, note.cipherId)
        val expected = winners.associateWith { checkNotNull(host.store().keptPayloadValues(it, family)) }
        val crypto = RecordingCrypto()
        val store = NativeAccountStore(host.database, host.token, Primitives(crypto))
        assertEquals(expected, store.smallKeptValues(family, winners))
        assertEquals(4, crypto.derived.size)
        crypto.assertWiped()

        host.driver.execute(null, "DELETE FROM nativePayload WHERE entryId = ?", 1) {
            bindBytes(0, original.toByteArray())
        }
        assertEquals(expected - original, store.smallKeptValues(family, winners))
        crypto.assertWiped()
    }
}
