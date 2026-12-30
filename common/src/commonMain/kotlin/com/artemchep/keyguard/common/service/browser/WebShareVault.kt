package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.ArgbColor
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DownloadAttachmentRequest
import com.artemchep.keyguard.common.model.displayName
import com.artemchep.keyguard.common.service.dragout.PreparedContent
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.common.usecase.GetCollections
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.screen.toVaultItemIcon
import com.artemchep.keyguard.feature.sharing.ShareError
import com.artemchep.keyguard.feature.sharing.ShareViolation
import com.artemchep.keyguard.feature.sharing.SharedItem
import com.artemchep.keyguard.feature.sharing.WebAttachment
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.feature.sharing.WebManifest
import com.artemchep.keyguard.util.foundation.crypto.createSha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/** Local presentation only. Never retain the source cipher in a prompt or add its icon to the manifest. */
class WebAvatar(
    val icon: VaultItemIcon,
    val accentLight: ArgbColor,
    val accentDark: ArgbColor,
    val active: Boolean,
    val reprompt: Boolean,
)

internal class WebItem(
    val ref: SharedItem,
    val name: String,
    val account: String,
    val reprompt: Boolean,
    val type: DSecret.Type,
    val avatar: WebAvatar,
)

internal class WebShareVault(
    private val profiles: GetProfiles,
    private val ciphers: GetCiphers,
    private val collections: GetCollections,
    private val prepare: PrepareAttachmentContent,
    private val appIcons: Flow<Boolean> = flowOf(false),
    private val websiteIcons: Flow<Boolean> = flowOf(false),
) {
    private fun eligible(itemId: String? = null) =
        combine(profiles(), ciphers(), collections()) { accounts, items, groups ->
            val visible = accounts.filterNot { it.hidden }.associate { it.accountId to it.displayName }
            items.mapNotNull { item ->
                if (itemId != null && item.id != itemId) return@mapNotNull null
                val account = visible[item.accountId] ?: return@mapNotNull null
                if (!item.canShare(groups)) return@mapNotNull null
                account to item
            }
        }

    /** One eligible match, even when the same local id exists in several accounts. */
    suspend fun item(id: String): WebItem = withContext(Dispatchers.Default) {
        val (account, item) = eligible(id).first().single()
        item.webItem(account, appIcons.first(), websiteIcons.first())
    }

    suspend fun items(): List<WebItem> = withContext(Dispatchers.Default) {
        val apps = appIcons.first()
        val sites = websiteIcons.first()
        eligible().first().map { (account, item) ->
            ensureActive()
            item.webItem(account, apps, sites)
        }.sortedBy { it.name.lowercase() }
    }

    // Revalidation and the live watcher do not need avatars.
    private fun DSecret.webItem(
        account: String,
        apps: Boolean,
        sites: Boolean,
    ) = WebItem(
        shareRef(),
        name,
        account,
        reprompt,
        type,
        WebAvatar(toVaultItemIcon(apps, sites), accentLight, accentDark, service.remote != null, reprompt),
    )

    private fun DSecret.shareRef() = SharedItem(accountId, id, revisionDate.toString())

    suspend fun current(item: WebItem) = eligible(item.ref.id).first().single {
        it.second.shareRef() == item.ref && it.second.reprompt == item.reprompt
    }.second

    suspend fun watch(item: WebItem) {
        eligible(item.ref.id).collect { entries -> check(entries.count { it.second.shareRef() == item.ref } == 1) }
    }

    suspend fun validate(
        item: WebItem,
        parts: List<WebPart>,
    ) {
        val fresh = WebCatalog().build(current(item))
        check(parts.size == fresh.size && parts.indices.all { parts[it].sameAs(fresh[it]) })
    }

    suspend fun withPayload(
        item: WebItem,
        selected: List<WebPart>,
        checkActive: suspend () -> Unit,
        limits: WebLimits = WebLimits.local,
        typedFields: Boolean = false,
        use: suspend (ByteArray, List<WebAttachment>) -> Unit,
    ) {
        require(limits == limits.bounded())
        val cipher = current(item)
        val fields = selected.filter { it.file == null }
        val attachments = selected.mapNotNull { it.file }
        require(selected.isNotEmpty() && fields.size <= limits.fields)
        require(attachments.size <= limits.files)
        val snapshots = mutableListOf<PreparedContent>()
        try {
            var remaining = limits.fileBytes.toLong()
            val descriptors = attachments.map { file ->
                checkActive()
                val request = PrepareAttachmentContent.Request(
                    attachment = DownloadAttachmentRequest.ByLocalCipherAttachment(cipher, file),
                    name = file.fileName,
                    maximumBytes = remaining.coerceAtLeast(1L),
                    memoryLimitBytes = READ_SIZE.toLong(),
                )
                val content = prepare(request) {}
                snapshots += content
                require(content.size >= 0)
                if (content.size > remaining) throw ShareViolation(ShareError.LIMIT_EXCEEDED)
                remaining -= content.size
                WebManifest.FileInfo(file.fileName, content.size.toInt(), content.digest(checkActive))
            }
            val files = snapshots.map { content ->
                WebAttachment(content.size.toInt()) { AttachmentReader(content, checkActive) }
            }
            val metadata = encodeSelection(fields, descriptors, typedFields, limits)
            try {
                if (metadata.size > limits.manifestBytes) throw ShareViolation(ShareError.LIMIT_EXCEEDED)
                use(metadata, files)
            } finally {
                metadata.fill(0)
            }
        } finally {
            snapshots.forEach { it.close() }
        }
    }

    private fun encodeSelection(
        fields: List<WebPart>,
        files: List<WebManifest.FileInfo>,
        typedFields: Boolean,
        limits: WebLimits,
    ): ByteArray {
        if (typedFields) {
            val typed = fields.map { WebManifest.Field(it.label, it.value, it.kind) }
            val bytes = WebManifest(typed, files).encode()
            if (bytes.size <= limits.manifestBytes) return bytes
            // Optional hints must never crowd out an otherwise valid transfer.
            bytes.fill(0)
        }
        return WebManifest(fields.map { WebManifest.Field(it.label, it.value) }, files).encode()
    }

    // W1 declares digests up front. Hash and send from independent leases on the same verified snapshot.
    private suspend fun PreparedContent.digest(checkActive: suspend () -> Unit) = withContext(Dispatchers.IO) {
        checkActive()
        createSha256().use { hash ->
            if (size > 0) {
                openReader().use { reader ->
                    val buffer = ByteArray(minOf(size.toInt(), READ_SIZE))
                    try {
                        var offset = 0L
                        while (offset < size) {
                            checkActive()
                            val count = minOf(buffer.size, (size - offset).toInt())
                            check(reader.readAt(offset, buffer, 0, count) == count)
                            checkActive()
                            hash.update(buffer, 0, count)
                            offset += count
                        }
                    } finally {
                        buffer.fill(0)
                    }
                }
            }
            hash.doFinal().toHexString()
        }
    }

    private class AttachmentReader(
        private val content: PreparedContent,
        private val checkActive: suspend () -> Unit,
    ) : WebAttachment.Reader {
        private val reader = content.openReader()

        override suspend fun readAt(
            offset: Int,
            data: ByteArray,
            startIndex: Int,
        ): Int = withContext(Dispatchers.IO) {
            checkActive()
            reader.readAt(offset.toLong(), data, startIndex, data.size)
        }

        override fun close() {
            try {
                reader.close()
            } finally {
                content.close()
            }
        }
    }

    private companion object {
        const val READ_SIZE = 64 * 1024
    }
}
