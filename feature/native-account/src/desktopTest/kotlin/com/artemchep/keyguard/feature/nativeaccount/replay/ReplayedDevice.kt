package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings

/**
 * One device of a replayed trace.
 *
 * @property holdings what it holds, from the rules or, for what the rules do not decide, from
 * the trace.
 * @property answers the answers it works from. Worked out again where the model resets its
 * view: after a rule changed what they read, and after a direct change that is not `stale`.
 * @property chainEnds `tip`: the writer's record of its own chain ends, which its plan takes in as
 * `prev`. After an honest write the replay sets it ([TraceReplay]); a restore, a script or a
 * modified app's write sets it as the trace says.
 * @property modified `bad`: the device runs a modified app. The model's flag, which only the
 * giver side of an offer reads.
 */
class ReplayedDevice(
    var holdings: Holdings,
    var answers: DeviceAnswers,
    var chainEnds: Map<String, String> = emptyMap(),
    var modified: Boolean = false,
) {
    /** The device keeps answers the trace left stale (`stale`): they do not follow from what it holds. */
    var stale: Boolean = false

    fun recompute() {
        answers = DeviceAnswers.of(holdings)
        stale = false
    }
}
