package com.artemchep.keyguard.feature.home.vault.add

import app.cash.sqldelight.coroutines.asFlow
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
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
