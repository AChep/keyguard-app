package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass

import app.keemobile.kotpass.models.CustomIcon
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.platform.icon.normalizeIcon
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassCipher
import kotlin.uuid.Uuid

/** The sync planner skips unchanged entries. Fill only missing bindings, including
 * the three-way merge base, without touching revision times or pending edits. */
internal fun KeePassWriteBackBuffer.backfillImages(
    locals: List<BitwardenCipher>,
    remotes: Map<String, KeePassCipher>,
): List<BitwardenCipher> = locals.map { local ->
    val id = local.service.remote?.id ?: return@map local
    val remote = remotes[id] ?: return@map local
    val base = local.remoteEntity
    if (local.iconImage != null && (base == null || base.iconImage != null)) return@map local
    val binding = EntryImage.fromKeePass(local.accountId, remote.cipher.customIconUuid)
    val updated = local.copy(
        iconImage = local.iconImage ?: binding,
        remoteEntity = if (base != null && base.iconImage == null) base.copy(iconImage = binding) else base,
    )
    stageCipherUpsert(updated)
    updated
}

/** Keep the original KDBX bytes separately from the small, portable preview. */
internal class KeePassImageChanges(
    db: Database,
    private val accountId: String,
    catalog: Map<Uuid, CustomIcon>,
) {
    private val removed = mutableListOf<String>()
    private val changed = mutableMapOf<String, Pair<ByteArray, String?>>()
    val isEmpty get() = removed.isEmpty() && changed.isEmpty()

    init {
        val old = db.entryIconQueries.byAccount(accountId).executeAsList().associateBy { it.uuid }
        for ((uuid, icon) in catalog) {
            val id = uuid.toString()
            if (!icon.data.contentEquals(old[id]?.original)) {
                changed[id] = icon.data to normalizeIcon(icon.data)
            }
        }
        removed += old.keys.filter { Uuid.parse(it) !in catalog }
    }

    fun commit(db: Database) {
        removed.forEach { db.entryIconQueries.remove(accountId, it) }
        changed.forEach { (id, image) ->
            db.entryIconQueries.put(accountId, id, image.first, image.second)
        }
    }
}
