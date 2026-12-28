@file:Suppress("TooManyFunctions") // The cases that must rebuild, and what each sets up by SQL.

package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Planned
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.CountingDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.newItemId
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.laterBuildSettings
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Statements that add state still run the rebuild where a held header, a placed entry or a
 * stored row could read what they change. Each case is set up by SQL where no command makes it.
 * "Rebuilt" is a probe of the adaptive rebuild on the peer; then the peer equals a rebuild.
 */
class NativeStateAdditionDeclineTest {
    @Test
    fun headerUnplacedUnderTheArrivingStatementRebuilds() = sharedRoles {
        val entry = heldEntry()
        val (_, added) = secondCollection()
        peer.setEntry(entry, "auth = ?, collection = NULL", added)
        rebuilt("a header unplaced under the arriving statement") { receive(host, added) }
    }

    @Test
    fun headerWrittenByTheArrivingStatementRebuilds() = eachVaultRole {
        val entry = heldEntry()
        if (role == VaultRole.PRIVATE) {
            val settings = pending()
            peer.setEntry(entry, "dev = ?", settings.id)
            rebuilt("a header whose dev is the arriving settings") { settings.arrive() }
            return@eachVaultRole
        }
        withOther { other ->
            peer.setEntry(entry, "dev = ?", other.person)
            rebuilt("a header whose dev is the arriving personAdd") { receive(host, other.person) }
        }
    }

    @Test
    fun headerUnderAKeyTheStatementMakesHeldRebuilds() = sharedRoles {
        reopenWork { reopened ->
            peer.regenerate(peer.entriesOf(reopened.work, reopened.note.cipherId).first(), reopened.key)
            rebuilt("a rekey whose key a header of its collection carries") {
                receive(host, *reopened.rekeys.toTypedArray())
            }
        }
    }

    @Test
    fun entryPlacedInACollectionWhoseAccessIsGainedRebuilds() = sharedRoles {
        val entry = heldEntry()
        // On the host's devices the access comes with the `create`, whose id is the collection's.
        val (second, added) = secondCollection()
        peer.setEntry(entry, "collection = ?", second)
        rebuilt("an entry placed in the collection gained") { receive(host, added) }
    }

    @Test
    fun grantToAnotherPersonRebuildsWhileAKeptCopyIsPresent() = VaultRole.GUEST.withVault {
        withOther { other ->
            taken(host, other.person, other.device)
            val second = host.hostCreate("Second")
            val grant = host.hostGrant(second, primary.person, GrantLevel.View)
            host.saved(NativeChange.NewItem(noteRow("Kept"), second.toString()))
            handOver(host, peer)
            taken(host, host.hostRemove(RemovalTarget.Revoke(grant)))
            assertTrue(peer.copyCount() > 0, role.name)
            val toOther = host.hostGrant(collection, other.person, GrantLevel.View)
            rebuilt("a grant beside a kept copy") { receive(host, toOther) }
        }
    }

    @Test
    fun removalAndItsRekeysSignedTogetherRebuildOnTheSignerAndOnArrival() {
        CountingDriver(openDriver()).use { signer ->
            val host = firstDevice(name = "Host", driver = signer, type = AccountType.Shareable)
            CountingDriver(openDriver()).use { driver ->
                NativeVaultFixture(VaultRole.HOST, host, host, host.hostCreate("Family"), driver)
                    .removeWithRekeys(signer)
            }
        }
    }

    @Test
    fun grantRebuildsWhereTheRowsAreOfAnotherModel() = sharedRoles {
        withOther { other ->
            taken(host, other.person, other.device)
            val grant = host.hostGrant(collection, other.person, GrantLevel.View)
            peer.execute("UPDATE nativeAccountState SET rowsModel = -1 WHERE accountId = ?", peer.accountId)
            rebuilt("a grant over rows of another model") { receive(host, grant) }
        }
    }

    @Test
    fun renameRebuildsWhereItsArrivalChecksAHeldSignature() = sharedRoles {
        withOther { other ->
            taken(host, other.person, other.device)
            // As where the key of a statement was not there when it came.
            peer.execute(
                "UPDATE nativeStatement SET personSigned = NULL WHERE accountId = ? AND statementId = ?",
                peer.accountId,
                other.device,
            )
            val rename = pending()
            rebuilt("a rename that checks a held signature") { rename.arrive() }
            val checked = "SELECT personSigned FROM nativeStatement " +
                "WHERE accountId = ? AND statementId = x'${other.device}'"
            assertEquals(listOf("1"), peer.rows(checked, 1), role.name)
        }
    }

    @Test
    fun readableCollectionWithEntriesAndNoRowRebuildsAndGetsItsRowsBack() = eachVaultRole {
        val row = sharedNote()
        peer.execute("DELETE FROM collection WHERE accountId = ? AND collectionId = ?", peer.accountId, "$collection")
        peer.execute("DELETE FROM cipher WHERE accountId = ? AND cipherId = ?", peer.accountId, row.cipherId)
        val arrival = pending()
        rebuilt("a statement beside a readable collection with entries and no row") { arrival.arrive() }
        assertNotNull(peer.collectionRow("$collection"), role.name)
        assertNotNull(peer.cipher(row.cipherId), role.name)
    }

    @Test
    fun strayCollectionRowRebuildsAndIsGone() = eachVaultRole {
        val stray = newItemId().toString()
        peer.execute(
            "INSERT INTO collection (collectionId, accountId, data, revision) " +
                "SELECT ?, accountId, data, revision FROM collection WHERE accountId = ? AND collectionId = ?",
            stray,
            peer.accountId,
            "$collection",
        )
        assertNotNull(peer.collectionRow(stray), role.name)
        val arrival = pending()
        rebuilt("a statement beside a stray collection row") { arrival.arrive() }
        assertNull(peer.collectionRow(stray), role.name)
    }

    @Test
    fun purgeAndGrantTakenTogetherRebuild() = sharedRoles {
        val row = sharedNote()
        withOther { other ->
            taken(host, other.person, other.device)
            val purge = assertIs<NativeHostAnswer.Signed>(host.purge(listOf(host.read(row.cipherId))))
            val grant = host.hostGrant(collection, other.person, GrantLevel.View)
            rebuilt("a purge and a grant in one arrival") { receive(host, purge.statements.first(), grant) }
            assertNull(peer.cipher(row.cipherId), role.name)
        }
    }
}

/** A statement of the six kinds the peer does not hold yet: its id, and how it arrives. */
private class Pending(
    val id: Id,
    val arrive: () -> Unit,
)

/** A minimum version above this build's. */
private const val LATER_BUILD = 2uL

/** The most `rekey`s the removal's command signs. */
private const val REKEYS = 16

/** How many bytes smaller than the whole plan the removal is: too small for some keyboxes. */
private const val SMALLER_BY = 400

/** [block] on the peer runs the adaptive rebuild; then the peer's rows are those a rebuild gives. */
private fun NativeVaultFixture.rebuilt(
    what: String,
    block: () -> Unit,
) {
    val before = driver.rebuildCostProbes
    block()
    val probes = driver.rebuildCostProbes
    peer.checkAgainstRebuild()
    assertTrue(probes > before, "${role.name}: $what took the cheap plan.")
}

/** [NativeVaultFixture.receive], then the peer equals a rebuild. */
private fun NativeVaultFixture.taken(
    from: SyncDevice,
    vararg ids: Id,
) {
    receive(from, *ids)
    peer.checkAgainstRebuild()
}

/** A note the host saves in the shared collection; the peer holds it. */
private fun NativeVaultFixture.sharedNote(): BitwardenCipher {
    val row = noteRow("Shared")
    host.saved(NativeChange.NewItem(row, collection.toString()))
    handOver(host, peer)
    return row
}

/** A header the peer holds, of a note in the shared collection. */
private fun NativeVaultFixture.heldEntry(): Id = peer.entriesOf(collection, sharedNote().cipherId).first()

/**
 * A collection the host makes, and the statement that gives the primary's person access to it,
 * which the peer has not taken: the `create` on the host's devices, a `grant` on a guest's.
 */
private fun NativeVaultFixture.secondCollection(): Pair<Id, Id> {
    val second = host.hostCreate("Second")
    if (role == VaultRole.HOST) return second to second
    taken(host, second)
    return second to host.hostGrant(second, primary.person, GrantLevel.Edit)
}

/** A rename of the host, or in a private account, a raise of the minimum version. */
private fun NativeVaultFixture.pending(): Pending {
    if (role == VaultRole.PRIVATE) {
        val raise = host.laterBuildSettings(LATER_BUILD)
        takeByHand(host, host, Bundle(statements = listOf(raise)))
        return Pending(Statements(host.primitives).idOf(raise.toByteArray())) { receiveBytes(host, raise) }
    }
    val rename = assertIs<NativeHostAnswer.Signed>(host.rename(host.person, "Boss")).statements.single()
    return Pending(rename) { receive(host, rename) }
}

/** [block] with another person the host invited; their device's database is released after. */
private fun NativeVaultFixture.withOther(block: (SyncDevice) -> Unit) {
    val other = inviteGuest(host, "Other")
    other.driver.use { block(other) }
}

/**
 * Ann and Ben read the shared collection, Cy reads Work. The host removes Cy with a removal too
 * small for every keybox, so `rekey`s follow it in the same command. The signer's driver is
 * [signer].
 */
private fun NativeVaultFixture.removeWithRekeys(signer: CountingDriver) {
    val work = host.hostCreate("Work")
    host.saved(NativeChange.NewItem(noteRow("At work"), work.toString()))
    val readers = listOf("Ann", "Ben").map { inviteGuest(host, it) }
    val cy = inviteGuest(host, "Cy")
    try {
        readers.forEach { host.hostGrant(collection, it.person, GrantLevel.View) }
        host.hostGrant(work, cy.person, GrantLevel.View)
        handOver(host, peer)
        val before = signer.rebuildCostProbes
        val signed = host.removeLeavingKeyboxes(RemovalTarget.PersonRemove(cy.person))
        assertTrue(signed.size > 1, "No rekey followed the removal: $signed")
        assertTrue(signer.rebuildCostProbes > before, "The signer took the cheap plan.")
        rebuilt("the removal and its rekeys") { receive(host, *signed.toTypedArray()) }
    } finally {
        (readers + cy).forEach { it.driver.close() }
    }
}

/**
 * [this] host removes [target] through the app's command, by a signer whose removal is too small
 * for every keybox: the keyboxes left out go in the `rekey`s it signs after. Every statement it signed.
 */
private fun SyncDevice.removeLeavingKeyboxes(target: RemovalTarget): List<Id> {
    val size = when (val whole = locked { HostStatementWriter(primitives).plan(store(), target) }) {
        is Planned.Ready -> whole.plan.size
        is Planned.Refused -> error("$this: $whole")
    }
    val signer = NativeHostSigner(testNativeCrypto, REKEYS, removalLimit = size - SMALLER_BY)
    val (account, mark) = accountId to removalPreview(target, signer).mark
    val answer = command { db, seed, now, after -> signer.remove(db, account, target, mark, seed, now, after) }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements
}

/** Sets [columns] of the held header [entry] on [this] device by SQL, each `?` to [value]. */
private fun SyncDevice.setEntry(
    entry: Id,
    columns: String,
    value: Id,
) {
    val values = List(columns.count { it == '?' }) { value }.toTypedArray()
    execute("UPDATE nativeEntry SET $columns WHERE accountId = ? AND entryId = ?", *values, accountId, entry)
}

/** Runs [sql] on [this] device's database under its lock, binding ids as bytes and text as text. */
private fun SyncDevice.execute(
    sql: String,
    vararg values: Any,
) = locked {
    driver.execute(null, sql, values.size) {
        values.forEachIndexed { index, value ->
            when (value) {
                is Id -> bindBytes(index, value.toByteArray())
                is String -> bindString(index, value)
                else -> error("No binding for $value")
            }
        }
    }
}
