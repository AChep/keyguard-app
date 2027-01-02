package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeCharge
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeKind
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeUsed
import com.artemchep.keyguard.feature.nativeaccount.keep.UtcDay
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** The day of the table `nativeIntake`: the device's clock at [now] in days since the epoch, UTC. */
internal fun intakeDay(now: Instant): Long = UtcDay.of(now).number

internal fun nextIntakeDay(now: Instant): Instant =
    Instant.fromEpochSeconds((intakeDay(now) + 1) * 1.days.inWholeSeconds)

/** Emits each time a day of [clock] begins ([intakeDay]): what counts as today changes with it. */
internal fun intakeDayStarts(clock: Clock): Flow<Unit> = flow {
    while (true) {
        val now = clock.now()
        delay(nextIntakeDay(now) - now)
        emit(Unit)
    }
}

/**
 * What one account took in of each person, by day and kind, inside the caller's transaction.
 */
internal class NativeIntakeStore(
    private val database: Database,
    private val accountId: String,
) {
    private val queries = database.nativeIntakeQueries

    /** What the table holds for [day]: each row a person's bytes of one kind. */
    fun used(day: Long): IntakeUsed = IntakeUsed(
        queries.getByDay(accountId, day).executeAsList().mapNotNull { row ->
            val kind = kindOf(row.kind) ?: return@mapNotNull null
            IntakeCharge(Id.of(row.person), kind, row.bytes)
        },
    )

    /** A range can charge only one person's balance. Read it afresh for each admission. */
    fun used(
        day: Long,
        person: Id,
        kind: IntakeKind,
    ): IntakeUsed {
        val bytes = queries.getBytes(accountId, person.toByteArray(), day, columnOf(kind))
            .executeAsOneOrNull() ?: return IntakeUsed.None
        return IntakeUsed(listOf(IntakeCharge(person, kind, bytes)))
    }

    /** Adds [charges] to the rows of [day]. */
    fun add(
        day: Long,
        charges: Collection<IntakeCharge>,
    ) {
        charges.forEach { charge ->
            if (charge.bytes <= 0L) return@forEach
            queries.add(
                accountId = accountId,
                person = charge.person.toByteArray(),
                day = day,
                kind = columnOf(charge.kind),
                bytes = charge.bytes,
            )
        }
    }

    /** Deletes the rows of the days before [day]. */
    fun deleteBefore(day: Long) {
        queries.deleteBefore(accountId, day)
    }

    companion object {
        fun columnOf(kind: IntakeKind): String = when (kind) {
            IntakeKind.Statements -> "statements"
            IntakeKind.Entries -> "entries"
            IntakeKind.Answers -> "answers"
            IntakeKind.BlobRanges -> "blobRanges"
        }

        fun kindOf(column: String): IntakeKind? = IntakeKind.entries.firstOrNull { columnOf(it) == column }
    }
}

/** The pass by the clock's part: the rows of `nativeIntake` of days before yesterday go. */
internal fun deleteOldIntake(
    database: Database,
    accountId: String,
    today: UtcDay,
) {
    NativeIntakeStore(database, accountId).deleteBefore(today.previous().number)
}
