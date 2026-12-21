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
import com.artemchep.keyguard.util.foundation.crypto.createSha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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
    private fun eligible() = combine(profiles(), ciphers(), collections()) { accounts, items, groups ->
        val visible = accounts.filterNot { it.hidden }.associate { it.accountId to it.displayName }
        items.mapNotNull { item ->
            val account = visible[item.accountId] ?: return@mapNotNull null
            if (!item.canShare(groups)) return@mapNotNull null
            account to item
        }
    }

    // Build avatars only for the picker snapshot, never during revalidation or on each vault change.
    suspend fun items(): List<WebItem> {
        val apps = appIcons.first()
        val sites = websiteIcons.first()
        return eligible().first().map { (account, item) ->
            WebItem(
                item.shareRef(),
                item.name,
                account,
                item.reprompt,
                item.type,
                WebAvatar(
                    item.toVaultItemIcon(apps, sites),
                    item.accentLight,
                    item.accentDark,
                    item.service.remote != null,
                    item.reprompt,
                ),
            )
        }.sortedBy { it.name.lowercase() }
    }

    private fun DSecret.shareRef() = SharedItem(accountId, id, revisionDate.toString())

    suspend fun current(item: WebItem) = eligible().first().single {
        it.second.shareRef() == item.ref && it.second.reprompt == item.reprompt
    }.second

    suspend fun watch(item: WebItem) {
        eligible().collect { entries -> check(entries.count { it.second.shareRef() == item.ref } == 1) }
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
        use: suspend (ByteArray, List<WebAttachment>) -> Unit,
    ) {
        require(limits == limits.bounded())
        val cipher = current(item)
        val fields = selected.filter { it.file == null }.map { Field(it.label, it.value) }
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
                FileInfo(file.fileName, content.size.toInt(), content.digest(checkActive))
            }
            val files = snapshots.map { content ->
                WebAttachment(content.size.toInt()) { AttachmentReader(content, checkActive) }
            }
            val metadata = Json.encodeToString(Manifest(fields, descriptors)).encodeToByteArray()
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

    @Serializable
    private class Field(
        val label: String,
        val value: String,
    )

    @Serializable
    private class FileInfo(
        val name: String,
        val size: Int,
        val sha256: String,
    )

    @Serializable
    private class Manifest(
        val fields: List<Field>,
        val files: List<FileInfo>,
    )

    private companion object {
        const val READ_SIZE = 64 * 1024
    }
}
