package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice

internal fun NativeTestAccount.rebuildSnapshot() = rebuildSnapshot(driver, accountId)

internal fun SyncDevice.rebuildSnapshot() = rebuildSnapshot(driver, accountId)

/** Compare the persisted result including row order, pending asks and the successful pass timestamp. */
private fun rebuildSnapshot(
    driver: SqlDriver,
    accountId: String,
): Map<String, List<String>> {
    fun rows(
        sql: String,
        columns: Int,
    ) = queryRows(driver, accountId, sql, columns)
    return nativeSnapshot(driver, accountId) + mapOf(
        "asks" to rows(
            "SELECT hex(collection), hex(item), kind, hex(entryId) FROM nativeAsk " +
                "WHERE accountId = ? ORDER BY 1, 2, 3, 4",
            4,
        ),
        "revision" to rows("SELECT revision FROM nativeAccountState WHERE accountId = ?", 1),
        "cipherRevisions" to rows(
            "SELECT cipherId, dataRevCounter FROM cipher WHERE accountId = ? ORDER BY cipherId",
            2,
        ),
        "folderRevisions" to rows(
            "SELECT folderId, revision FROM folder WHERE accountId = ? ORDER BY folderId",
            2,
        ),
        "collectionRevisions" to rows(
            "SELECT collectionId, revision FROM collection WHERE accountId = ? ORDER BY collectionId",
            2,
        ),
        "meta" to rows("SELECT data FROM meta WHERE accountId = ?", 1),
    )
}
