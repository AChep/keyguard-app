package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.collections
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.auth.nativeaccount.peopleQuery
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.smallShare
import com.artemchep.keyguard.feature.auth.nativeaccount.storedToken
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.provider.nativeaccount.people.NativeThisDevice
import com.artemchep.keyguard.provider.nativeaccount.share.byMailbox
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_native_refused_stopped
import com.artemchep.keyguard.res.native_account_too_old
import com.artemchep.keyguard.res.native_collection_save_choose
import com.artemchep.keyguard.res.native_collection_save_none
import com.artemchep.keyguard.res.native_collection_save_syncing
import com.artemchep.keyguard.res.native_collection_save_view_only
import com.artemchep.keyguard.res.native_collections_none_shared
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Who can read a native account's collections, and which collections this device's person reads. */
@Suppress("TooManyFunctions") // The cases, and what they read.
class NativeCollectionReadersTest {
    private val owner = nativePerson("0a", "Alex", isHost = true, isOwn = true)
    private val jordan = nativePerson("0b", "Jordan", grants = listOf(FAMILY to GrantLevel.Edit))
    private val robin = nativePerson("0c", "Robin", grants = listOf(FAMILY to GrantLevel.View))

    private fun readers(
        collection: Id,
        vararg people: NativePerson,
    ) = nativeCollectionReaders(collection, people.toList()).map { it.person.name to it.level }

    @Test
    fun `the owner reads every collection, and a guest what they were given`() {
        assertEquals(
            listOf(
                "Alex" to NativeCollectionLevel.Owner,
                "Jordan" to NativeCollectionLevel.Edit,
                "Robin" to NativeCollectionLevel.View,
            ),
            readers(FAMILY, robin, jordan, owner),
        )
        assertEquals(listOf("Alex" to NativeCollectionLevel.Owner), readers(WORK, robin, jordan, owner))
    }

    @Test
    fun `two grants on one collection are one person, at the higher level`() {
        val both = nativePerson("0b", "Jordan", listOf(FAMILY to GrantLevel.View, FAMILY to GrantLevel.Edit))
        assertEquals(
            listOf("Alex" to NativeCollectionLevel.Owner, "Jordan" to NativeCollectionLevel.Edit),
            readers(FAMILY, owner, both),
        )
        // Revoking edit leaves the view they were given before.
        val left = nativePerson(
            id = "0b",
            name = "Jordan",
            grants = listOf(FAMILY to GrantLevel.View),
            revoked = listOf(FAMILY to GrantLevel.Edit),
        )
        assertEquals(NativeCollectionLevel.View, nativeCollectionLevel(FAMILY, left))
    }

    @Test
    fun `a revoked grant and a removed person read nothing`() {
        val revoked = nativePerson("0b", "Jordan", revoked = listOf(FAMILY to GrantLevel.Edit))
        assertEquals(
            listOf("Alex" to NativeCollectionLevel.Owner),
            readers(FAMILY, owner, revoked, robin.copy(active = false)),
        )
    }

    @Test
    fun `a guest's device lists its own person first`() {
        val alex = owner.copy(isOwn = false)
        val own = robin.copy(isOwn = true)
        assertEquals(listOf("Robin", "Alex", "Jordan"), readers(FAMILY, alex, jordan, own).map { it.first })
    }

    @Test
    fun `the collections are those this person reads now, by name`() {
        val rows = listOf(
            nativeCollection(WORK, "work"),
            nativeCollection(FAMILY, "Family"),
            // A copy kept after access ended, and a private vault's one collection.
            nativeCollection("8f7e4a52-8f3c-4f8e-9d0b-111111111111", "Kept", readOnly = true),
            nativeCollection(TRAVEL.toString(), "Hidden", hidden = true),
        )
        val people = listOf(owner, jordan)
        val shown = nativeReadCollections(people, rows, mapOf(FAMILY.toString() to 8))
        assertEquals(listOf("Family" to 8, "work" to 0), shown.map { it.name to it.items })
        assertEquals(listOf(true, false), shown.map { it.shared })
        // The guest's row of a collection they can no longer read may still be there for a moment.
        val guest = listOf(owner.copy(isOwn = false), jordan.copy(isOwn = true))
        val read = nativeReadCollections(guest, rows, emptyMap()).single()
        assertEquals(FAMILY, read.id)
        assertEquals(NativeCollectionLevel.Edit, read.ownLevel)
    }

    @Test
    fun `a collection without a name or an item has not arrived`() {
        fun items(
            name: String,
            count: Int,
        ) = nativeReadCollections(
            people = listOf(owner),
            collections = listOf(nativeCollection(FAMILY, name)),
            items = mapOf(FAMILY.toString() to count),
        ).single().items
        assertNull(items(shortId(FAMILY), 0))
        assertEquals(0, items("Family", 0))
        // Its name may arrive after its items.
        assertEquals(2, items(shortId(FAMILY), 2))
    }

    @Test
    fun `the items are the account's own, without those in the trash`() {
        val family = setOf(FAMILY.toString())
        val ciphers = listOf(
            createSecret("1", accountId = ACCOUNT, collectionIds = family),
            createSecret("2", accountId = ACCOUNT, collectionIds = family),
            createSecret("3", accountId = ACCOUNT, collectionIds = family, deletedDate = TEST_INSTANT),
            createSecret("4", accountId = "other", collectionIds = family),
            createSecret("5", accountId = ACCOUNT, collectionIds = setOf(WORK.toString())),
        )
        assertEquals(
            mapOf(FAMILY.toString() to 2, WORK.toString() to 1),
            nativeCollectionItems(ACCOUNT, ciphers),
        )
    }

    @Test
    fun `people of one name are told apart by their short id, and you are not`() = runBlocking {
        val screen = NativeFakeScreen()
        try {
            val names = screen.create().nativeShownNames(
                listOf(
                    owner,
                    jordan,
                    nativePerson("0d", "Jordan"),
                    nativePerson("0e", "Alex"),
                    nativePerson("0f", null),
                    nativePerson("1f", "Robin", active = false),
                ),
            )
            assertEquals(
                mapOf(
                    owner.id to "Alex",
                    jordan.id to "generic_detail_pair:Jordan,0b000000",
                    idOf("0d") to "generic_detail_pair:Jordan,0d000000",
                    idOf("0e") to "generic_detail_pair:Alex,0e000000",
                    idOf("0f") to "native_person_unnamed",
                ),
                names,
            )
        } finally {
            screen.scope.cancel()
        }
    }

    // ---------------------------------------------------------------- where an item can be saved

    private fun reason(
        own: NativePerson,
        writable: Map<Id, Boolean>,
        device: NativeThisDevice? = NativeThisDevice(idOf("dd"), stopped = false),
    ) = nativeSaveReason(NativePeopleNow(listOf(own), device), writable)

    @Test
    fun `a missing choice says what to do about it`() {
        val guest = nativePerson(
            id = "0b",
            name = "Jordan",
            grants = listOf(FAMILY to GrantLevel.Edit, TRAVEL to GrantLevel.View),
            isOwn = true,
        )
        assertEquals(Res.string.native_collection_save_none, reason(owner, emptyMap()))
        assertEquals(Res.string.native_collections_none_shared, reason(guest, emptyMap()))
        assertEquals(Res.string.native_collection_save_view_only, reason(guest, mapOf(TRAVEL to false)))
        // Edit access, and no key for it here yet.
        val waiting = mapOf(FAMILY to false, TRAVEL to false)
        assertEquals(Res.string.native_collection_save_syncing, reason(guest, waiting))
        assertEquals(Res.string.native_collection_save_syncing, reason(owner, mapOf(WORK to false)))
        assertEquals(Res.string.native_collection_save_choose, reason(guest, mapOf(FAMILY to true, TRAVEL to false)))
    }

    @Test
    fun `a device that cannot change the account says so before anything else`() {
        val old = NativeThisDevice(idOf("dd"), stopped = false, belowMinimum = true)
        assertEquals(Res.string.native_account_too_old, reason(owner, emptyMap(), old))
        assertEquals(Res.string.native_account_too_old, reason(owner, mapOf(WORK to false), old))
        val stopped = NativeThisDevice(idOf("dd"), stopped = true)
        assertEquals(Res.string.error_native_refused_stopped, reason(owner, emptyMap(), stopped))
        // Nothing is said until the people are read.
        assertNull(reason(owner, emptyMap(), device = null))
        assertNull(nativeSaveReason(NativePeopleNow(emptyList(), null), emptyMap()))
    }

    // ---------------------------------------------------------------- an account with its statements

    private fun SyncDevice.now(token: NativeAccountToken? = storedToken()): NativeCollectionsNow? = runBlocking {
        nativeCollectionsNowFlow(
            accountId = accountId,
            tokenFlow = flowOf(token),
            people = peopleQuery().peopleNow(accountId),
            collections = collections(),
            ciphers = flowOf(emptyList()),
        ).first()
    }

    @Test
    fun `an account shows its collections on both sides, and none once access ends`() {
        val small = smallShare()
        val host = assertNotNull(small.host.now())
        assertTrue(host.active && host.owner && !host.tooOld)
        assertEquals(listOf("Family"), host.collections.map { it.name })
        assertEquals(2, host.collections.single().readers.size)
        val guest = assertNotNull(small.ann.now())
        assertTrue(guest.active)
        assertFalse(guest.owner)
        assertEquals(NativeCollectionLevel.Edit, guest.collections.single().ownLevel)
        assertEquals(listOf(true, false), guest.collections.single().readers.map { it.person.isOwn })

        small.host.hostRemove(RemovalTarget.Revoke(small.grant))
        handOver(small.host, small.ann)
        assertFalse(assertNotNull(small.host.now()).collections.single().shared)
        // Their copy is a row of its own, and not one of the vault's collections.
        val after = assertNotNull(small.ann.now())
        assertEquals(1, runBlocking { small.ann.collections().first() }.size)
        assertEquals(emptyList(), after.collections)
        assertTrue(after.active)
    }

    @Test
    fun `a person removed from the account has no collections there`() {
        val small = smallShare()
        small.host.hostRemove(RemovalTarget.PersonRemove(small.ann.person))
        byMailbox(small.host, small.ann)
        val now = assertNotNull(small.ann.now())
        assertFalse(now.active)
        assertEquals(emptyList(), now.collections)
    }

    @Test
    fun `a private account, and one that is gone, have none to show`() {
        val private = firstDevice()
        assertEquals(NativeCollectionsNow.None, private.now())
        assertEquals(NativeCollectionsNow.None, private.now(token = null))
    }
}
