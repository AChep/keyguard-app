package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.model.DAppLinkSyncCategory
import com.artemchep.keyguard.feature.p2psync.model.DeviceCaps
import com.artemchep.keyguard.feature.p2psync.model.EntryKind

// TEST ONLY: a test device that runs a build from before some kinds were added. A pass of
// its own, such as AppLinkTestDevice.receive, is the first one after it updates.

/** Signs the record of this device as a build that does not know the [kinds] does. */
internal fun AppLinkTestDevice.forgetKinds(vararg kinds: EntryKind) {
    val names = kinds.map { it.wireName }.toSet()
    check(signOwnRecord(DeviceCaps.CURRENT.copy(kinds = DeviceCaps.CURRENT.kinds - names))) {
        "$name does not know these kinds already."
    }
}

/**
 * Merges the roster of [from], then the envelope it sends, as a pass of a build that does
 * not know the [kinds] does: it has no category for them.
 */
internal suspend fun AppLinkTestDevice.receiveWithout(
    from: AppLinkTestDevice,
    vararg kinds: EntryKind,
) {
    val local = from.localEnvelope()
    val known = newCategories().all.filter { it.kind !in kinds }
    db.transaction {
        val pass = AppLinkSyncPass(
            database = db,
            membership = membership(),
            crypto = crypto,
            categories = AppSyncCategories(known),
            enabled = DAppLinkSyncCategory.entries.toSet(),
            now = now,
        )
        pass.applyRoster(local.roster)
        pass.applyEnvelope(from.deviceId, local.envelope)
        pass.publishUnrecorded()
    }
}
