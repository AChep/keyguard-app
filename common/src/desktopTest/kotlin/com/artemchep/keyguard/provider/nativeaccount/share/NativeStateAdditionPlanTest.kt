package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.collectionReadOnly
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Statements that add state and touch no item rewrite only names and stale `collection` rows.
 * The costs are read on the peer before the reference rebuild, which itself reads every item.
 */
class NativeStateAdditionPlanTest {
    @Test
    fun grantToAnotherPersonRewritesNoItemOnTheSignerAndOnArrival() = sharedRoles {
        val row = noteRow("Existing")
        peer.saved(NativeChange.NewItem(row, collection.toString()))
        handOver(peer, host)
        val other = inviteGuest(host, "Other")
        other.driver.use {
            handOver(host, peer)
            val cipher = peer.read(row.cipherId)
            if (role == VaultRole.HOST) {
                val (account, shared, to) = Triple(peer.accountId, collection, other.person)
                withoutRebuild("a grant signed") {
                    peer.signNow { db, seed, now, after ->
                        grant(db, account, shared, to, GrantLevel.View, seed, now, after)
                    }
                }
            } else {
                val grant = host.hostGrant(collection, other.person, GrantLevel.View)
                withoutRebuild("a grant taken") { receive(host, grant) }
            }
            assertEquals(cipher, peer.read(row.cipherId), role.name)
        }
    }

    @Test
    fun guestsFirstGrantOfAnEmptyCollectionWritesItsRowThenItsEntriesArrive() = VaultRole.GUEST.withVault {
        val second = host.hostCreate("Second")
        withoutRebuild("a create of a collection the guest cannot read") { receive(host, second) }
        assertEquals(null, peer.storedRow(second), role.name)
        val grant = host.hostGrant(second, primary.person, GrantLevel.Edit)
        withoutRebuild("the first grant") { receive(host, grant) }
        assertFalse(peer.collectionReadOnly(second), role.name)
        val row = noteRow("Later")
        host.saved(NativeChange.NewItem(row, second.toString()))
        handOver(host, peer)
        assertNotNull(peer.cipher(row.cipherId), role.name)
        assertEquals("Second", peer.storedRow(second), role.name)
    }

    @Test
    fun editGrantAfterAViewGrantOnlyClearsReadOnly() = VaultRole.GUEST.withVault {
        val viewed = host.hostCreate("Viewed")
        host.hostGrant(viewed, primary.person, GrantLevel.View)
        val row = noteRow("Shown")
        host.saved(NativeChange.NewItem(row, viewed.toString()))
        handOver(host, peer)
        assertTrue(peer.collectionReadOnly(viewed), role.name)
        val cipher = peer.read(row.cipherId)
        val edit = host.hostGrant(viewed, primary.person, GrantLevel.Edit)
        withoutRebuild("an Edit grant") { receive(host, edit) }
        assertFalse(peer.collectionReadOnly(viewed), role.name)
        assertEquals(cipher, peer.read(row.cipherId), role.name)
    }

    @Test
    fun createWritesItsRowOnTheSignerAndOnAnotherHostDevice() = VaultRole.HOST.withVault {
        val account = peer.accountId
        val mine = withoutRebuild("a create signed") {
            peer.signNow { db, seed, now, after -> createCollection(db, account, "Mine", seed, now, after) }.first()
        }
        assertEquals("Mine", peer.storedRow(mine), role.name)
        assertFalse(peer.collectionReadOnly(mine), role.name)
        val shared = host.hostCreate("Shared")
        withoutRebuild("a create taken") { receive(host, shared) }
        assertFalse(peer.collectionReadOnly(shared), role.name)
        handOver(host, peer)
        assertEquals("Shared", peer.storedRow(shared), role.name)
    }

    @Test
    fun createAndGrantInEitherOrderOrTogetherWriteTheSameRows() = VaultRole.GUEST.withVault {
        val orders = listOf<(Id, Id) -> Unit>(
            { create, grant ->
                withoutRebuild("create first") { receive(host, create) }
                withoutRebuild("then its grant") { receive(host, grant) }
            },
            { create, grant ->
                withoutRebuild("grant first") { receive(host, grant) }
                withoutRebuild("then its create") { receive(host, create) }
            },
            { create, grant -> withoutRebuild("both at once") { receive(host, create, grant) } },
        )
        val collections = orders.mapIndexed { index, order ->
            val create = host.hostCreate("Order $index")
            order(create, host.hostGrant(create, primary.person, GrantLevel.Edit))
            create
        }
        // `collectionReadOnly` fails where the row is missing.
        collections.forEach { assertFalse(peer.collectionReadOnly(it), role.name) }
        handOver(host, peer)
        assertEquals(List(orders.size) { "Order $it" }, collections.map { peer.storedRow(it) }, role.name)
    }

    @Test
    fun renameRewritesTheNamesWithItsRecordWithoutItAndWhenItComesLater() = sharedRoles {
        peer.clearProfileName()
        if (role == VaultRole.HOST) {
            val (account, of) = peer.accountId to host.person
            withoutRebuild("a rename signed with its record") {
                peer.signNow { db, seed, now, after -> rename(db, account, of, "Boss", seed, now, after) }
            }
            assertEquals("Boss", peer.profileName(), role.name)
            assertEquals("Boss", peer.organizationName(), role.name)
            return@sharedRoles
        }
        val guest = assertIs<NativeHostAnswer.Signed>(host.rename(primary.person, "Ed")).statements.single()
        withoutRebuild("a guest's rename without its record") { receive(host, guest) }
        val boss = assertIs<NativeHostAnswer.Signed>(host.rename(host.person, "Boss")).statements.single()
        withoutRebuild("the host's rename without its record") { receive(host, boss) }
        handOver(host, peer)
        assertEquals("Ed", peer.profileName(), role.name)
        assertEquals("Boss", peer.organizationName(), role.name)
    }

    @Test
    fun sharedNamesFollowRenamesUntilGivenALocalLabel() {
        val host = shareableHost()
        val guest = inviteGuest(host, "Ann")
        handOver(host, guest)
        assertIs<NativeHostAnswer.Signed>(host.rename(guest.person, "Anna"))
        handOver(host, guest)
        assertEquals("Anna", guest.profileName())
        guest.locked { db ->
            val profile = db.profileQueries.getByAccountId(guest.accountId).executeAsOne().data_
            db.profileQueries.insert(
                profileId = profile.profileId,
                accountId = guest.accountId,
                data = profile.copy(name = "Local account", useNativePersonName = false),
            )
        }
        assertIs<NativeHostAnswer.Signed>(host.rename(guest.person, "Ann B."))
        assertIs<NativeHostAnswer.Signed>(host.rename(host.person, "Sam"))
        handOver(host, guest)
        assertEquals("Local account", guest.profileName())
        assertEquals("Sam", host.profileName())
        assertEquals("Sam", guest.organizationName())
    }

    @Test
    fun settingsAboveThisBuildMakeEveryRowReadOnlyAndARaiseThatFlipsNothingWritesNone() = eachVaultRole {
        val collections = listOf(collection) + if (role == VaultRole.PRIVATE) emptyList() else extraCollections()
        collections.forEach { assertFalse(peer.collectionReadOnly(it), role.name) }
        val raise = host.laterBuildSettings(2uL)
        takeByHand(host, host, Bundle(statements = listOf(raise)))
        withoutRebuild("a raise above this build") { receiveBytes(host, raise) }
        collections.forEach { assertTrue(peer.collectionReadOnly(it), role.name) }
        val revisions = peer.collectionRevisions()
        val again = host.laterBuildSettings(3uL)
        takeByHand(host, host, Bundle(statements = listOf(again)))
        withoutRebuild("a raise that flips nothing") { receiveBytes(host, again) }
        assertEquals(revisions, peer.collectionRevisions(), role.name)
    }

    @Test
    fun invitationOnTheHostAndItsStatementsOnAThirdDeviceRebuildNothing() = sharedRoles {
        if (role == VaultRole.HOST) {
            // The helper checks against the reference rebuild, which never probes the cost.
            val probes = driver.rebuildCostProbes
            inviteGuest(peer, "Invited").driver.use {
                assertEquals(probes, driver.rebuildCostProbes, role.name)
            }
            return@sharedRoles
        }
        val other = inviteGuest(host, "Other")
        other.driver.use {
            val grant = host.hostGrant(collection, other.person, GrantLevel.View)
            withoutRebuild("personAdd, deviceAdd and grant") { receive(host, other.person, other.device, grant) }
            assertTrue(peer.state().isActive(other.device), role.name)
        }
    }

    @Test
    fun rekeyAloneAfterARemovalWritesOnlyTheRowItReopens() = sharedRoles {
        val work = host.hostCreate("Work")
        if (role == VaultRole.GUEST) host.hostGrant(work, primary.person, GrantLevel.Edit)
        host.saved(NativeChange.NewItem(noteRow("At work"), work.toString()))
        val ben = inviteGuest(host, "Ben")
        ben.driver.use {
            handOver(host, peer)
            val removal = host.removeWithoutKnowing(removed = ben.person, unknown = work)
            receive(host, removal)
            peer.checkAgainstRebuild()
            assertTrue(peer.collectionReadOnly(work), role.name)
            val rekeys = assertIs<NativeHostAnswer.Signed>(host.hostRekey()).statements
            assertTrue(rekeys.isNotEmpty(), role.name)
            withoutRebuild("a rekey on its own") { receive(host, *rekeys.toTypedArray()) }
            assertFalse(peer.collectionReadOnly(work), role.name)
        }
    }

    @Test
    fun rekeyWhoseKeyIdAHeaderOfAnotherCollectionCarriesRebuildsNothing() = sharedRoles {
        val home = noteRow("At home")
        host.saved(NativeChange.NewItem(home, collection.toString()))
        reopenWork { reopened ->
            // A header reads its `gen` as a key of its own collection: this one reads nothing new.
            peer.regenerate(peer.entriesOf(collection, home.cipherId).first(), reopened.key)
            withoutRebuild("a rekey whose key id a header of another collection carries") {
                receive(host, *reopened.rekeys.toTypedArray())
            }
        }
    }
}

/**
 * What a rebuild on the peer reads or writes. None moves where the statements were planned:
 * `rebuildCostProbes` is the first read of the adaptive rebuild, which a declined plan runs.
 */
private fun NativeVaultFixture.costs(): Map<String, Int> = mapOf(
    "fullRebuildReads" to driver.fullRebuildReads,
    "rebuildChainPages" to driver.rebuildChainPages,
    "changedFactWrites" to driver.changedFactWrites,
    "cipherWrites" to driver.cipherUpdates + driver.cipherRevisionUpdates,
    "rebuildCostProbes" to driver.rebuildCostProbes,
)

/** [block] on the peer runs no rebuild; then the peer's rows are those a rebuild gives. */
private fun <T> NativeVaultFixture.withoutRebuild(
    what: String,
    block: () -> T,
): T {
    val before = costs()
    val result = block()
    assertEquals(before, costs(), "${role.name}: $what")
    peer.checkAgainstRebuild()
    return result
}

/** Two more collections, each readable by the primary's person; the peer holds them. */
private fun NativeVaultFixture.extraCollections(): List<Id> = List(2) { index ->
    val extra = host.hostCreate("Extra $index")
    if (role == VaultRole.GUEST) host.hostGrant(extra, primary.person, GrantLevel.Edit)
    extra
}.also { handOver(host, peer) }

/**
 * [this] host's device signs [block] as the app's command does, without the reference rebuild
 * of [command]; the ids it signed.
 */
private fun SyncDevice.signNow(
    block: NativeHostSigner.(Database, ByteArray, Instant, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
): List<Id> {
    val answer = runBlocking { commandNow(block) }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements
}

/** The name of [this] device's stored `collection` row of [collection]; null where it has none. */
private fun SyncDevice.storedRow(collection: Id): String? = locked { db ->
    db.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()
        ?.takeIf { it.accountId == accountId }
        ?.data_
        ?.name
}

private fun SyncDevice.collectionRevisions(): List<String> =
    rows("SELECT collectionId, revision FROM collection WHERE accountId = ? ORDER BY 1", 2)

private fun SyncDevice.profileName(): String? = locked { db ->
    db.profileQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_?.name
}

private fun SyncDevice.organizationName(): String? = locked { db ->
    db.organizationQueries.getByAccountId(accountId).executeAsOneOrNull()?.data_?.name
}

/** Clears the name the user gave the account here: the next names write fills it from the record. */
private fun SyncDevice.clearProfileName() = locked { db ->
    val profile = checkNotNull(db.profileQueries.getByAccountId(accountId).executeAsOneOrNull()).data_
    db.profileQueries.insert(profileId = profile.profileId, accountId = accountId, data = profile.copy(name = ""))
}
