package com.artemchep.keyguard.provider.keyguard.applink

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.CipherId
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.common.usecase.CipherSnapshotKey
import com.artemchep.keyguard.common.usecase.impl.saveReport
import com.artemchep.keyguard.feature.p2psync.session.BlobExchange
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.MarkAllWatchtowerAlertAsReadImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.MarkWatchtowerAlertAsReadImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.MarkWatchtowerAlertsAsReadImpl
import com.artemchep.keyguard.provider.keyguard.sync.KeyguardSyncExchange

// TEST ONLY: the Watchtower alerts of a test device, and which of them are read.

/**
 * Writes the alert of the [type] with the [value] on the item [cipherId], as Watchtower
 * does: its token stands on the [remoteId] of the item, the same on every device. Adds
 * the item first if it is new. An item without a remote id gives its alert no token.
 */
internal suspend fun AppLinkTestDevice.putAlert(
    cipherId: String,
    remoteId: String?,
    value: String = "password",
    type: Long = DWatchtowerAlertType.WEAK_PASSWORD.value,
    threat: Boolean = true,
) {
    dbManager.mutate("test") { database ->
        database.transaction {
            if (database.cipherQueries.getByCipherId(cipherId).executeAsOneOrNull() == null) {
                database.insertUploadTestAccount()
                val cipher = testCipher(
                    localId = cipherId,
                    remoteId = remoteId ?: cipherId,
                    localRevisionDate = now(),
                    remoteRevisionDate = now(),
                    attachments = emptyList(),
                )
                database.cipherQueries.insert(
                    cipherId = cipher.cipherId,
                    accountId = cipher.accountId,
                    folderId = cipher.folderId,
                    data = cipher,
                    updatedAt = now(),
                )
            }
            val counter = database.cipherQueries
                .getByCipherId(cipherId)
                .executeAsOne()
                .dataRevCounter
            val token = if (threat) WatchtowerSyncToken.forLink(database, crypto)?.of(remoteId, type, value) else null
            database.watchtowerThreatQueries.saveReport(
                key = CipherSnapshotKey(cipherId, counter),
                previouslyReported = false,
                value = value,
                threat = threat,
                type = type,
                reportedAt = now(),
                version = "1",
                syncToken = token,
            )
        }
    }.bind()
}

// Drive the same queued pass as the foreground worker after each committed user read.
private suspend fun AppLinkTestDevice.flushReads() {
    if (db.appLinkMembershipOrNull() != null) materialize()
}

internal suspend fun AppLinkTestDevice.readAlertsOf(cipherId: String) {
    MarkWatchtowerAlertAsReadImpl(dbManager)(CipherId(cipherId)).bind()
    flushReads()
}

internal suspend fun AppLinkTestDevice.readAlertsOf(cipherIds: Set<String>) {
    MarkWatchtowerAlertsAsReadImpl(dbManager)(cipherIds.mapTo(mutableSetOf(), ::CipherId)).bind()
    flushReads()
}

internal suspend fun AppLinkTestDevice.readAllAlerts() {
    MarkAllWatchtowerAlertAsReadImpl(dbManager)().bind()
    flushReads()
}

/** `true` if the alert of the [type] on the item [cipherId] is read. */
internal fun AppLinkTestDevice.isAlertRead(
    cipherId: String,
    type: Long = DWatchtowerAlertType.WEAK_PASSWORD.value,
): Boolean = db.watchtowerThreatQueries
    .getThreats()
    .executeAsList()
    .single { it.cipherId == cipherId && it.type == type }
    .read

/** The tokens of the alerts other linked apps read, by the device that shares them. */
internal fun AppLinkTestDevice.receivedAlertReads(): Map<String, Set<String>> = db.watchtowerThreatReadQueries
    .getAll()
    .executeAsList()
    .groupBy({ it.token }, { it.deviceId })
    .mapValues { (_, devices) -> devices.toSet() }

/** The tokens of the alerts this app shares as read. */
internal fun AppLinkTestDevice.ownAlertReads(): Set<String> = db.watchtowerThreatOwnReadQueries
    .getAll()
    .executeAsList()
    .mapTo(mutableSetOf()) { it.token }

/** Makes this app share the [tokens] as read, as taking over the entry of a device that left does. */
internal fun AppLinkTestDevice.adoptAlertReads(tokens: Collection<String>) = db.transaction {
    val received = db.watchtowerThreatReadQueries
    val entryId = "adopted"
    tokens.forEach { token ->
        received.insert(entryId = entryId, deviceId = "gone", token = token, groupId = P2pGroupId.APP_LINK_ID)
    }
    db.watchtowerThreatOwnReadQueries.adoptEntry(entryId = entryId, now = time)
    received.deleteByEntryId(entryId = entryId)
}

/** Deletes the item [cipherId], with its alerts, as removing its account does. */
internal fun AppLinkTestDevice.removeItem(cipherId: String) {
    db.cipherQueries.deleteByCipherId(cipherId)
}

/** A real pass with a controlled exchange so tests can inspect each published snapshot. */
internal fun AppLinkTestDevice.readSync(exchange: KeyguardSyncExchange) = AppLinkSync(
    db = dbManager,
    crypto = crypto,
    inbox = components.inbox,
    exchange = { exchange },
    sessions = { components.registry },
    service = service,
    categories = AppSyncCategories.default(
        hashOf = { BlobExchange.hashOf(crypto, it) },
        received = components.receivedBlobs,
        sha256 = crypto::sha256,
        now = now,
    ),
    switches = switches,
    blobs = components.blobs,
    logRepository = LogRepositoryBridge(emptyList()),
    now = now,
)
