package com.artemchep.keyguard.feature.nativeaccount.account

import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement

// What this build implements, the account's minimum, and what a build below the minimum
// may still do.

/** Highest production writer. Historical readers are independent of this value. */
val IMPLEMENTED_VERSION: ULong = AccountFormats.WriterNames.keys.max()

/** Reader levels are cumulative within this account family. Writers may be retired separately. */
class AccountFormats(
    readers: Set<ULong>,
    writers: Set<ULong>,
) {
    val readable = readers.sorted()
    private val writable = writers.toSet()

    init {
        require(readable.isNotEmpty() && 0uL !in readable && readable.last() == readable.size.toULong())
        require(readable.containsAll(writable))
    }

    fun canOpen(level: ULong?): Boolean = level != null && level in readable

    fun writer(minimum: ULong): ULong? = minimum.takeIf { it in writable }

    fun canRaise(
        from: ULong,
        to: ULong,
    ): Boolean = from in writable && to in writable && to > from && to - from == 1uL

    /** Both levels must already have passed admission. Never pass an unverified wire prefix. */
    fun storageAfter(
        current: ULong,
        incoming: ULong,
    ): ULong {
        require(canOpen(current) && canOpen(incoming))
        return maxOf(current, incoming)
    }

    /** Only call after bounding the object and reading its version prefix. */
    fun admission(
        version: ULong,
        minimum: ULong,
    ): FormatAdmission = when {
        !canOpen(version) -> FormatAdmission.NewReader
        version > minimum -> FormatAdmission.AfterMinimum(version)
        else -> FormatAdmission.Eligible
    }

    companion object {
        // Add a reader only alongside its codecs. Enable its writer after the rollout tests.
        val WriterNames = listOf(FormatNames.V1).associateBy { it.version.toULong() }
        val Current = AccountFormats(setOf(FORMAT_VERSION), WriterNames.keys)
    }
}

sealed interface FormatAdmission {
    data object Eligible : FormatAdmission
    data object NewReader : FormatAdmission
    data class AfterMinimum(val required: ULong) : FormatAdmission
}

/**
 * The account's minimum version, read off [counting], the statements that count, in any order:
 * the highest `version` among `genesis` and every `settings` that counts, and never below
 * format 1. A `settings` at or below it changes nothing.
 *
 * A `settings` is a kind only the host signs, and the host's statements count by their
 * signature alone: nothing makes one void once it counted, so the minimum
 * only rises as statements are taken.
 */
internal fun minimumVersionOf(counting: Collection<Statement>): ULong {
    var minimum = FIRST_VERSION
    counting.forEach { statement ->
        val version = when (statement) {
            is Genesis -> statement.version
            is Settings -> statement.version
            else -> null
        }
        if (version != null && version > minimum) minimum = version
    }
    return minimum
}

/** A settings statement above the initial minimum travels as an upgrade notice. */
internal val Statement.raisedMinimum: ULong?
    get() = (this as? Settings)?.version?.takeIf { it > FIRST_VERSION }

/** Format version 1: no account's minimum is below it. */
private const val FIRST_VERSION = 1uL
