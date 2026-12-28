package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.chain.EntryVerdict
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A shareable account's host statements with the native library's cryptography: keyboxes
 * sealed with X25519 and ML-KEM-1024 open with their person's sealing secret alone, to secrets
 * that match their commitments, and every plan's size and `prev` are its statement's.
 */
class HostRoundTripTest {
    private val fixture =
        HostFixture(codec = HostCodec(NativeCryptoAdapter, NativeCryptoAdapter::signingKey))

    @Test
    fun `grant, revoke, personRemove and rekey through the native library`() {
        val collection = fixture.create()
        val ann = fixture.guest("Ann")
        val ben = fixture.guest("Ben")
        val annPhone = fixture.device(ann)
        val annGrant = fixture.grant(collection, ann)
        val first = fixture.openKey(collection)
        val bens = fixture.grant(collection, ben, GrantLevel.View)
        for ((person, grant) in listOf(ann to annGrant, ben to bens)) {
            val opened = fixture.opened(grant.statement.statement.id, person).single()
            assertContentEquals(fixture.secrets.getValue(CollectionKey(collection, first)), opened.secret)
        }
        assertTrue(fixture.openedByAnyone(annGrant.statement.statement.id, ben).isEmpty())
        val entries = fixture.chain(annPhone, annGrant.statement.statement.id, first, 3)
        fixture.hold(entries)

        // Ann's grant revoked: a new key for Ben and the host alone; Ann's entries inside count.
        val revoke = fixture.remove(RemovalTarget.Revoke(annGrant.statement.statement.id))
        val newest = revoke.newKeys.single().key
        assertContentEquals(newest.secret, fixture.opened(revoke.statement.statement.id, ben).single().secret)
        assertContentEquals(newest.secret, fixture.opened(revoke.statement.statement.id, fixture.host).single().secret)
        assertTrue(fixture.openedByAnyone(revoke.statement.statement.id, ann).isEmpty())
        assertTrue(entries.all { fixture.answers().headers.verdicts[it.id] == EntryVerdict.Counts })

        // Ben removed, with his keybox left to a rekey: none is left here, so make one that is.
        val cara = fixture.guest("Cara")
        fixture.grant(collection, cara, GrantLevel.View)
        val removal = fixture.removeLeaving(
            RemovalTarget.PersonRemove(ben.id),
            Leaving(true, emptySet(), CutLevel.Default),
        )
        fixture.hostTakes(removal.statement)
        fixture.keep(removal.newKeys)
        assertEquals(listOf(cara.id), removal.plan.leftOut.keyboxes)
        assertTrue(isRekeyNeeded(fixture.held, fixture.secrets.keys))
        val rekeyed = fixture.rekeyed()
        val finished = assertNotNull(rekeyed.statement)
        fixture.hostTakes(finished)
        val rekey = assertIs<Rekey>(finished.statement)
        assertEquals(cara.id, rekey.keys.boxes.single().person)
        val renewed = removal.newKeys.single().key
        assertContentEquals(renewed.secret, fixture.opened(rekey.id, cara).single().secret)
        assertTrue(fixture.openedByAnyone(rekey.id, ben).isEmpty())
        assertFalse(isRekeyNeeded(fixture.held, fixture.secrets.keys))
    }
}
