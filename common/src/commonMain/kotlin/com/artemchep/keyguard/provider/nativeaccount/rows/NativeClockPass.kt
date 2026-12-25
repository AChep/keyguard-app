package com.artemchep.keyguard.provider.nativeaccount.rows

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.keep.ClockDecision
import com.artemchep.keyguard.feature.nativeaccount.keep.UtcDay
import com.artemchep.keyguard.feature.nativeaccount.keep.decideByClock
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopies
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.deleteOldIntake
import kotlin.time.Instant

/**
 * The pass by the clock, inside the caller's transaction: for each held payload that has a "due
 * since" it asks `keep.decideByClock` and does what that answers. Erasing removes the bytes and
 * marks the row erased with the time; a payload a kept copy holds keeps its bytes for it
 * (`keep.erasedBytes`), and is erased for the collection as the device reads it, and the pass
 * that follows judges the items again, in the same transaction. A device that has stopped erases
 * nothing: the rules make nothing due on it. A device that is not enrolled, whose token names no
 * `deviceAdd` or holds no device keys, erases nothing and records nothing as found due, whatever
 * "due since" marks the table holds. The day it ran is recorded, and the rows of `nativeIntake`
 * of days before yesterday are deleted.
 *
 * The [NativeAccountStore] it is given is built from the token read under the lock.
 */
class NativeClockPass(private val primitives: Primitives) {
    /** @return the entries whose payloads it erased. */
    fun run(
        database: Database,
        store: NativeAccountStore,
        now: Instant,
    ): Set<Id> {
        val today = UtcDay.of(now)
        val erased = mutableSetOf<Id>()
        var recordToday = false
        if (store.isEnrolled) {
            store.forEachDue(today) { entry, since, last ->
                when (decideByClock(now, since, last)) {
                    ClockDecision.Erase -> erased += entry
                    ClockDecision.RecordToday -> recordToday = true
                    ClockDecision.NoChange -> Unit
                }
            }
        }
        if (erased.isNotEmpty()) {
            // A payload a kept copy holds is erased for the collection as the device reads it,
            // and keeps its bytes for the copy.
            val bytes = NativeKeptCopies(database, store).erasedBytes(erased)
            erased.forEach { store.erasePayload(it, now, keepBytes = it in bytes.bytesKept) }
        }
        // Erased rows must keep yesterday's mark. The pass below can start new timers.
        if (recordToday) store.recordFoundDue(today)
        if (erased.isNotEmpty()) {
            NativeAccountPass(database, store, primitives).run(NativeStored(erased = erased), now)
        }
        // What the device took in of each person: today's and yesterday's rows stay.
        deleteOldIntake(database, store.accountId, today)
        return erased
    }
}
