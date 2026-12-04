package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The content rows of [cipher]: its GPG key, environment, SSH key, card,
 * login, identity, bank account, driver's license, passport, websites,
 * custom fields, linked items and notes, in that order. [context] says what the rows may do, see [CipherContentContext].
 * [hasWiFi] shows the username of the login as the SSID of a Wi-Fi network.
 */
internal fun RememberStateFlowScope.cipherContentItems(
    context: CipherContentContext,
    cipher: DSecret,
    hasWiFi: Boolean,
) = flow<VaultViewItem> {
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
    emitAll(cipherUriItems(context, cipher))
    emitAll(cipherSshBookmarkItems(context, cipher))
    emitAll(cipherCustomFieldItems(context, cipher))
    emitAll(cipherRelationItems(context, cipher))
    emitAll(cipherNoteItems(context, cipher))
}
