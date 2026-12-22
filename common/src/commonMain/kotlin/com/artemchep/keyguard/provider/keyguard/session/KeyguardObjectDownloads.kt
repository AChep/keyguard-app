package com.artemchep.keyguard.provider.keyguard.session

import com.artemchep.keyguard.provider.keyguard.transport.RelayMailboxDownload
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The blob object each sync group could not finish fetching from the relay, see
 * [KeyguardObjectMailbox]. An Android background sync ends its session after a short
 * window, so a large object on a slow link arrives over several windows.
 *
 * One partial download per group survives between sessions while the group still wants
 * the blob under the same object key. The vault owns the cache and releases it on lock.
 */
class KeyguardObjectDownloads {
    private val lock = SynchronizedObject()

    private class Fetch(val hash: String) {
        var partial: RelayMailboxDownload? = null
    }

    private class Group(val visit: Visit, var fetch: Fetch?)

    private val groups = mutableMapOf<String, Group>()

    /** The relay item to resume first when this group next claims a blob. */
    fun heldItem(groupId: String): String? = synchronized(lock) { groups[groupId]?.fetch?.partial?.item }

    /** Hands the new visit only the bytes a previous fetch finished handing back. */
    internal fun visit(groupId: String, keyId: String): Visit = synchronized(lock) {
        val previous = groups[groupId]?.takeIf { it.visit.keyId == keyId }
        val visit = Visit(groupId, keyId)
        groups[groupId] = Group(visit, previous?.fetch?.takeIf { it.partial != null })
        visit
    }

    /** A retired worker may still claim blobs until its session finishes shutting down. */
    internal fun discard(groupId: String) = retainKey(groupId, null)

    /** A relay without storage cannot resume this fetch. A later join may support storage again. */
    internal fun discardPartial(groupId: String) = discardIf(groupId) { true }

    /** Keeps the visit only while its key is still usable, even between fetches. */
    internal fun retainKey(groupId: String, keyId: String?) {
        synchronized(lock) {
            if (groups[groupId]?.visit?.keyId != keyId) groups.remove(groupId)
        }
    }

    /** Invalidates one fetch without preventing the visit from fetching other blobs. */
    internal fun discardIf(groupId: String, obsolete: (hash: String) -> Boolean) {
        synchronized(lock) {
            val group = groups[groupId] ?: return
            val fetch = group.fetch ?: return
            if (obsolete(fetch.hash)) group.fetch = null
        }
    }

    /** Only the current visit may take or return a download. Only its fetch touches the bytes. */
    internal inner class Visit(private val groupId: String, val keyId: String) {
        internal suspend fun <T> withDownload(
            hash: String,
            item: String,
            block: suspend (RelayMailboxDownload) -> T,
        ): T {
            val fetch = Fetch(hash)
            val download = synchronized(lock) {
                val group = groups[groupId]?.takeIf { it.visit === this }
                val previous = group?.fetch?.partial
                group?.fetch = fetch
                previous?.takeIf { it.item == item }
            } ?: RelayMailboxDownload(item)
            try {
                return block(download)
            } finally {
                synchronized(lock) {
                    val group = groups[groupId]
                    if (group?.fetch === fetch) {
                        if (download.isResumable) fetch.partial = download else group.fetch = null
                    }
                }
            }
        }
    }
}
