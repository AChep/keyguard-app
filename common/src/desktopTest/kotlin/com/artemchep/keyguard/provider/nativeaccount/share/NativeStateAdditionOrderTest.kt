package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.nativeSnapshot
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeArrivals
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.lockedTakingRemovals
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The same statements, taken one at a time in any order, leave the same rows. Each order goes to
 * a device of its own, paired from the guest's first device before the host signs them: every
 * device starts from the same statements and entries, and the ids are the same in every order.
 */
class NativeStateAdditionOrderTest {
    @Test
    fun statementsTakenOneByOneInAnyOrderLeaveTheSameRows() = VaultRole.GUEST.withVault {
        host.saved(NativeChange.NewItem(noteRow("At home"), collection.toString()))
        handOver(host, primary)
        val devices = List(ORDERS) { pairDevice(primary, "Order $it") }
        try {
            // Each device also holds the `deviceAdd` of the ones paired after it.
            devices.forEach { handOver(primary, it) }
            val orders = ordersOf(signTheSet())
            val snapshots = orders.zip(devices) { order, device -> device.takeOneByOne(host, order) }
            snapshots.forEachIndexed { index, snapshot ->
                assertEquals(snapshots.first(), snapshot, "The order ${orders[index]} leaves other rows.")
            }
        } finally {
            devices.forEach { it.driver.close() }
        }
    }
}

private const val ORDERS = 6
private const val SEED = 17

/** What every row of a device shows of its account's id. */
private const val ACCOUNT = "ACCOUNT"

/**
 * The host signs, in this order: a `create`, its View grant to the guest, the invitation of
 * another person (`personAdd` and `deviceAdd`), a grant of the shared collection to them, a
 * rename of the guest, and an Edit grant to the guest. Then it saves a note in the new
 * collection, which goes with the entries. The ids, in signing order.
 */
private fun NativeVaultFixture.signTheSet(): List<Id> {
    val second = host.hostCreate("Second")
    val view = host.hostGrant(second, primary.person, GrantLevel.View)
    val other = inviteGuest(host, "Other")
    other.driver.close()
    val toOther = host.hostGrant(collection, other.person, GrantLevel.View)
    val rename = assertIs<NativeHostAnswer.Signed>(host.rename(primary.person, "Ed")).statements.single()
    val edit = host.hostGrant(second, primary.person, GrantLevel.Edit)
    host.saved(NativeChange.NewItem(noteRow("In second"), second.toString()))
    return listOf(second, view, other.person, other.device, toOther, rename, edit)
}

/** The signing order, its reverse, and shuffles of [signed] by a fixed seed: [ORDERS] different ones. */
private fun ordersOf(signed: List<Id>): List<List<Id>> {
    val random = Random(SEED)
    val orders = linkedSetOf(signed, signed.reversed())
    while (orders.size < ORDERS) orders += signed.shuffled(random)
    return orders.toList()
}

/**
 * [this] device takes [order] from [host] one statement at a time, each compared with a rebuild;
 * one that cannot be taken yet waits, as the engine's rules say. Then every one is held, and the
 * name records and entries come. The facts and rows of the device ([nativeSnapshot], which holds
 * the `profile` and `organization` rows with their names), its own account id and the state's
 * number aside.
 */
private fun SyncDevice.takeOneByOne(
    host: SyncDevice,
    order: List<Id>,
): Map<String, List<String>> {
    order.forEach { takeOne(host, it) }
    order.forEach { assertNotNull(store().statementBytes(it), "$this does not hold $it of $order.") }
    handOver(host, this)
    val facts = nativeSnapshot(driver, accountId).mapValues { (_, rows) -> rows.map { it.replace(accountId, ACCOUNT) } }
    // The state's number counts the transactions that took a statement, and one that waited is
    // taken in the same one as the statement it waited for: only `rowsModel` of that row stays.
    return facts + ("state" to facts.getValue("state").map { it.substringAfter('|') })
}

/** [this] device takes the statement [id] from [from], as an arrival does; then it equals a rebuild. */
private fun SyncDevice.takeOne(
    from: SyncDevice,
    id: Id,
) {
    val bytes = PublicBytes(checkNotNull(from.store().statementBytes(id)))
    val arrivals = NativeArrivals(primitives)
    val read = arrivals.read(Bundle(statements = listOf(bytes)))
    lockedTakingRemovals { db, removals ->
        arrivals.takeIn(db, accountId, from.device, read, emptySet(), now, removals)
    }
    checkAgainstRebuild()
}
