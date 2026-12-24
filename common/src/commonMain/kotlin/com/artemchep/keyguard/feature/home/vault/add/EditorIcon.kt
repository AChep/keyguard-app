package com.artemchep.keyguard.feature.home.vault.add

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileAccessToken
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.useDroppedCopy
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.platform.icon.MAX_ICON_INPUT
import com.artemchep.keyguard.platform.icon.normalizeIcon
import com.artemchep.keyguard.util.io.limitedTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable

@Serializable
internal data class EditorIcon(
    val fallback: KeePassIcon,
    val image: EntryImage? = null,
)

internal fun DSecret?.editorIcon() = EditorIcon(
    fallback = this?.customIcon ?: KeePassIcon.Key,
    image = this?.iconImage?.takeUnless { it == EntryImage.None },
)

internal suspend fun entryImageCatalog(
    vault: VaultDatabaseManager,
    ciphers: Flow<List<DSecret>>,
    account: Flow<String?>,
): Flow<List<EntryImage>> {
    val catalog = vault.get().bind().entryIconQueries.previews(EntryImage::preview)
        .asFlow().map { it.executeAsList() }
    return combine(catalog, ciphers, account) { icons, items, accountId ->
        val native = icons.filter { it.reference?.accountId == accountId }
        val inline = items.filter { it.accountId == accountId }
            .mapNotNull { it.iconImage?.takeIf(EntryImage::isInline) }
        (native + inline).distinctBy { it.png }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

internal suspend fun FileService.readEntryImage(info: FilePickerResult): EntryImage? =
    useDroppedCopy(info.uri.toString()) {
        runCatchingNonFatal {
            val bytes = withContext(Dispatchers.IO) {
                require((info.size ?: 0L) <= MAX_ICON_INPUT)
                readFromFile(info.uri.toString(), info.accessToken?.let(::FileAccessToken)) { source ->
                    source.limitedTo(MAX_ICON_INPUT.toLong()).readByteArray()
                }
            }
            withContext(Dispatchers.Default) {
                normalizeIcon(bytes)?.let { EntryImage(png = it) }
            }
        }.getOrNull()
    }
