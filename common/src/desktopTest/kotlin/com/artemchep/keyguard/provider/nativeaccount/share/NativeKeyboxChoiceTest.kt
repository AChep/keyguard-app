package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.CreateFields
import com.artemchep.keyguard.feature.nativeaccount.codec.GrantFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyRecord
import com.artemchep.keyguard.feature.nativeaccount.codec.KeySecret
import com.artemchep.keyguard.feature.nativeaccount.codec.KeyboxFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KeysFields
import com.artemchep.keyguard.feature.nativeaccount.codec.KindFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RekeyFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementSignatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.CarriesKeys
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.acct
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Storage opens only the keybox selected by the protocol. It uses the
 * first box for the person even if opening it fails. For a `create`, it takes only the declared key
 * from the host box. Regardless of arrival order, both signer and receiver must store the keys that
 * `KeyState` assigns to them.
 */
class NativeKeyboxChoiceTest {
    @Test
    fun `of two boxes for the person only the first gives keys, to the signing device and on arrival`() {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val work = h1.hostCreate("Work")
        val one = h1.newKey(work, seed = 1)
        val two = h1.newKey(work, seed = 2)
        h1.signAsHost(
            RekeyFields(
                KeysFields(
                    after = emptyList(),
                    new = listOf(one.record, two.record),
                    boxes = listOf(h1.boxFor(h1.person, one), h1.boxFor(h1.person, two)),
                ),
            ),
        )
        handOver(h1, h2)
        listOf(h1, h2).forEach { device ->
            val stored = device.storedKeys()
            assertTrue(CollectionKey(work, one.id) in stored, "$device: the first box's key is not stored.")
            assertFalse(CollectionKey(work, two.id) in stored, "$device: a key of the second box is stored.")
            device.assertHoldsWhatKeyStateSays()
        }
    }

    @Test
    fun `a first box that does not open is not passed over for the second`() {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val work = h1.hostCreate("Work")
        val key = h1.newKey(work, seed = 1)
        // Sealed for another account: it does not open in this one.
        val broken = h1.boxFor(h1.person, key, acct = Id.of(ByteArray(32) { 9 }))
        h1.signAsHost(
            RekeyFields(KeysFields(emptyList(), listOf(key.record), listOf(broken, h1.boxFor(h1.person, key)))),
        )
        handOver(h1, h2)
        listOf(h1, h2).forEach { device ->
            assertFalse(CollectionKey(work, key.id) in device.storedKeys(), "$device: the second box was opened.")
        }
    }

    @Test
    fun `a create gives the host its one key, and nothing of another key its box holds`() {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val work = h1.hostCreate("Work")
        // A key of Work, declared with no box: the host's devices do not hold it.
        val other = h1.newKey(work, seed = 1)
        h1.signAsHost(RekeyFields(KeysFields(after = emptyList(), new = listOf(other.record), boxes = emptyList())))
        // The host's box of a create holds that key too.
        val own = h1.newKey(collection = null, seed = 2)
        val boxes = listOf(h1.boxFor(h1.person, own, other))
        val create = h1.signAsHost(CreateFields(KeysFields(emptyList(), listOf(own.record), boxes)))
        handOver(h1, h2)
        listOf(h1, h2).forEach { device ->
            val stored = device.storedKeys()
            assertTrue(CollectionKey(create, own.id) in stored, "$device: the create's key is not stored.")
            assertFalse(CollectionKey(work, other.id) in stored, "$device: another declared key is stored.")
            device.assertHoldsWhatKeyStateSays()
        }
    }

    @Test
    fun `a create's box for a guest gives the guest nothing`() {
        val h1 = shareableHost("H1")
        val guest = inviteGuest(h1, "Gus")
        val own = h1.newKey(collection = null, seed = 1)
        val boxes = listOf(h1.boxFor(h1.person, own), h1.boxFor(guest.person, own))
        val create = h1.signAsHost(CreateFields(KeysFields(emptyList(), listOf(own.record), boxes)))
        handOver(h1, guest)
        assertTrue(guest.locked { create in guest.store().statements().statements })
        assertTrue(CollectionKey(create, own.id) in h1.storedKeys())
        assertFalse(CollectionKey(create, own.id) in guest.storedKeys(), "The guest's box was opened.")
        listOf(h1, guest).forEach { it.assertHoldsWhatKeyStateSays() }
    }

    @Test
    fun `a grant that comes before its collection's create gives the guest the key once the create comes`() {
        grantAndCreateInTwoArrivals(grantFirst = true)
    }

    @Test
    fun `a create that comes before its grant gives the guest the key once the grant comes`() {
        grantAndCreateInTwoArrivals(grantFirst = false)
    }

    /**
     * The host makes Work, writes an item into it and grants it to a guest. The guest is handed
     * the grant or the `create` alone, in an arrival of its own (the rules take the host's
     * statements before those before them), and the rest in a second one. Then it stores the
     * key and reads the item, and after each arrival it stores what `KeyState` says it holds.
     */
    private fun grantAndCreateInTwoArrivals(grantFirst: Boolean) {
        val host = shareableHost("H1")
        val guest = inviteGuest(host, "Gus")
        val work = host.hostCreate("Work")
        val row = noteRow("At work")
        host.saved(NativeChange.NewItem(row, work.toString()))
        val grant = host.hostGrant(work, guest.person, GrantLevel.View)
        val (first, second) = if (grantFirst) grant to work else work to grant
        val bytes = checkNotNull(host.locked { host.store().statementBytes(first) })
        takeByHand(guest, host, Bundle(statements = listOf(PublicBytes(bytes))))
        val held = guest.locked { guest.store().statements().statements.keys }
        assertTrue(first in held && second !in held, "The first arrival is not the one statement.")
        guest.assertHoldsWhatKeyStateSays()

        handOver(host, guest)
        val key = host.storedKeys().single { it.collection == work }
        assertEquals(setOf(key), guest.storedKeys())
        guest.assertHoldsWhatKeyStateSays()
        assertEquals("At work", guest.cipher(row.cipherId)?.data_?.name, "The guest does not read the item.")
    }

    @Test
    fun `two creates that share a first key's id each give it, to a guest granted one, in either order`() {
        val h1 = shareableHost("H1")
        val guest = inviteGuest(h1, "Gus")
        // One record in two `create`s: one key id, for each of the two collections.
        val shared = h1.newKey(collection = null, seed = 1)
        fun create() = h1.signAsHost(
            CreateFields(KeysFields(emptyList(), listOf(shared.record), listOf(h1.boxFor(h1.person, shared)))),
        )
        val one = create()
        h1.hostGrant(one, guest.person, GrantLevel.View)
        // The guest holds the grant and the first create, and stores the key for its collection.
        handOver(h1, guest)
        assertEquals(setOf(CollectionKey(one, shared.id)), guest.storedKeys())
        guest.assertHoldsWhatKeyStateSays()
        // The second comes after the grant: the grant's box gives the key for it too.
        val two = create()
        handOver(h1, guest)
        val both = setOf(CollectionKey(one, shared.id), CollectionKey(two, shared.id))
        assertEquals(both, guest.storedKeys())
        guest.assertHoldsWhatKeyStateSays()
        // A second device of the guest's takes the grant and both creates at once, by its pairing.
        val later = pairDevice(guest, "Gus 2")
        assertEquals(both, later.storedKeys())
        later.assertHoldsWhatKeyStateSays()
        assertEquals(both, h1.storedKeys().filterTo(mutableSetOf()) { it.key == shared.id })
        h1.assertHoldsWhatKeyStateSays()
    }

    @Test
    fun `a key that several boxes held before hold is opened from one of them once it is declared`() {
        val host = shareableHost("H1")
        val guest = inviteGuest(host, "Gus")
        val own = host.newKey(collection = null, seed = 1)
        val work = host.signAsHost(
            CreateFields(KeysFields(emptyList(), listOf(own.record), listOf(host.boxFor(host.person, own)))),
        )
        // Three grants of Work, each with a box for the guest that holds its one key.
        val grants = listOf(GrantLevel.View, GrantLevel.Edit, GrantLevel.View).map { level ->
            val keys = KeysFields(emptyList(), emptyList(), listOf(host.boxFor(guest.person, own)))
            host.signAsHost(GrantFields(work, guest.person, level, keys))
        }
        val bytes = grants.map { id -> PublicBytes(checkNotNull(host.locked { host.store().statementBytes(id) })) }
        takeByHand(guest, host, Bundle(statements = bytes))
        val key = CollectionKey(work, own.id)
        val boxes = guest.locked {
            val held = guest.store().statements().statements
            assertFalse(work in held, "The create came with the grants.")
            grants.count { id ->
                val grant = held[id] as? CarriesKeys
                grant?.keys?.boxes.orEmpty().any { it.person == guest.person && own.id in it.keys }
            }
        }
        assertEquals(3, boxes, "Not every grant holds the key for the guest.")
        assertTrue(guest.storedKeys().isEmpty())

        // The create comes: one box gives the key, and no other is opened for it.
        val counted = OpenedKeyboxes(testNativeCrypto)
        guest.primitives = Primitives(counted)
        handOver(host, guest)
        assertEquals(setOf(key), guest.storedKeys())
        assertEquals(1, counted.opened, "Boxes opened once the create came.")
        guest.assertHoldsWhatKeyStateSays()
    }

    /** TEST ONLY: the test's crypto, counting each keybox it opens (the label `keybox`). */
    private class OpenedKeyboxes(private val inner: NativeAccountCrypto) : NativeAccountCrypto by inner {
        var opened = 0

        override fun x25519MlKemOpen(
            labelPrefix: String,
            label: String,
            context: ByteArray,
            x25519Secret: ByteArray,
            mlKemDecapsulationKey: ByteArray,
            sealed: ByteArray,
        ): ByteArray? {
            if (label == labelPrefix + "keybox") opened++
            return inner.x25519MlKemOpen(labelPrefix, label, context, x25519Secret, mlKemDecapsulationKey, sealed)
        }
    }

    /** TEST ONLY: a new key's secret, its record and its id, of [collection]; null for a `create`'s. */
    private class NewKey(
        val secret: ByteArray,
        val record: KeyRecord,
        val id: Id,
    )

    private fun SyncDevice.newKey(
        collection: Id?,
        seed: Int,
    ): NewKey {
        val keys = CollectionKeys(primitives)
        val secret = Random(seed).nextBytes(32)
        val commit = keys.commitment(secret)
        return NewKey(secret, KeyRecord(collection, commit, emptyList()), keys.keyId(collection, commit, emptyList()))
    }

    /** TEST ONLY: a keybox of [keys] for [person], whose public sealing key [this] device reads, sealed in [acct]. */
    private fun SyncDevice.boxFor(
        person: Id,
        vararg keys: NewKey,
        acct: Id = this.acct,
    ): KeyboxFields {
        val sealKey = checkNotNull(locked { store().personKeys(person) }).sealKey
        return CollectionKeys(primitives).sealKeybox(acct, person, sealKey, keys.map { KeySecret(it.id, it.secret) })
    }
}

/**
 * TEST ONLY: [this] host's device signs a statement of [kind] with the person's key, on the
 * basis of what it holds, and takes it as the host's signer takes what it signs; its id.
 */
private fun SyncDevice.signAsHost(kind: KindFields): Id {
    val codec = Statements(primitives)
    val bytes = locked {
        val basis = statementBasis(store().statements())
        codec.write(StatementFields(StatementCommon(acct, basis.by, basis.n, basis.prev), kind), signer().key)
    }
    val read = assertIs<Read.Ok<StatementObject>>(codec.read(bytes)).value
    val statement = read.toStatement(StatementSignatures(person = true, device = false))
    return signByModule { _, _ -> NativeSigned(FinishedStatement(bytes, statement)) }
}
