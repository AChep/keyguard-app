package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.transformShapes
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.flow.toList

/**
 * Materialize the fields and details once for a given item, access decision and display
 * settings. Resolving a URI or refreshing an expiring placeholder only replaces the
 * website and SSH bookmark rows. The surrounding actions keep their original owner.
 */
internal class CipherContentItems(
    private val fields: List<VaultViewItem>,
    private val details: List<VaultViewItem>,
    private val links: (CipherWebsites) -> Flow<VaultViewItem>,
) {
    suspend fun items(websites: CipherWebsites): List<VaultViewItem> = buildList {
        addAll(fields)
        links(websites).toCollection(this)
        addAll(details)
    }
}

/** [hasWiFi] shows the login username as the SSID of a Wi-Fi network. */
internal suspend fun RememberStateFlowScope.cipherContentItems(
    context: CipherContentContext,
    cipher: DSecret,
    hasWiFi: Boolean,
    leading: Flow<VaultViewItem> = emptyFlow(),
    trailing: Flow<VaultViewItem> = emptyFlow(),
): CipherContentItems {
    val fields = flow {
        emitAll(leading)
        emitAll(cipherGpgKeyItems(context, cipher))
        emitAll(cipherEnvironmentItems(context, cipher))
        emitAll(cipherSshKeyItems(context, cipher))
        emitAll(cipherCardItems(context, cipher))
        emitAll(cipherLoginItems(context, cipher, hasWiFi))
        emitAll(cipherIdentityItems(context, cipher))
        emitAll(cipherBankAccountItems(context, cipher))
        emitAll(cipherDriversLicenseItems(context, cipher))
        emitAll(cipherPassportItems(context, cipher))
        emitAll(cipherSecureNoteItems(context, cipher))
    }.toList().transformShapes()
    val details = flow {
        emitAll(cipherCustomFieldItems(context, cipher))
        emitAll(cipherRelationItems(context))
        emitAll(cipherNoteItems(context, cipher))
        emitAll(trailing)
    }.toList().transformShapes()
    return CipherContentItems(fields, details) { websites ->
        flow {
            emitAll(cipherUriItems(context, cipher, websites))
            emitAll(cipherSshBookmarkItems(context, cipher, websites.connectableBookmarks))
        }
    }
}
