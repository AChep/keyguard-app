package com.artemchep.keyguard.feature.nativeaccount.replay

/**
 * What a replay of one suite did: events judged by a rule, events only applied, snapshots
 * compared. A reason to apply a part that is not on the fence's list ([ReplayFence.APPLIED])
 * fails the replay.
 */
class Tally {
    var files = 0
    var events = 0
    var snapshots = 0
    val judged = sortedMapOf<String, Int>()
    val applied = sortedMapOf<String, Int>()

    fun judged(what: String) {
        judged[what] = (judged[what] ?: 0) + 1
    }

    fun applied(what: String) {
        if (what !in ReplayFence.APPLIED) {
            throw AssertionError("A reason to apply that is not on the fence's list: $what")
        }
        applied[what] = (applied[what] ?: 0) + 1
    }

    /** Every count, one line each, as [REPLAY_COUNTS] has them for a suite. */
    fun counts(suite: String): String = buildString {
        appendLine("suite $suite: $files files, $events events, $snapshots device snapshots compared")
        judged.forEach { (what, count) -> appendLine("judged $count $what") }
        applied.forEach { (what, count) -> appendLine("applied $count $what") }
    }

    fun report(
        suite: String,
        millis: Long,
    ): String = buildString {
        appendLine("suite $suite: $files files, $events events, $snapshots device snapshots compared, $millis ms")
        judged.forEach { (what, count) -> appendLine("  judged   %7d  %s".format(count, what)) }
        applied.forEach { (what, count) ->
            val verdict = ReplayFence.APPLIED.getValue(what).verdict.label
            appendLine("  applied  %7d  %s  [%s]".format(count, what, verdict))
        }
    }
}
