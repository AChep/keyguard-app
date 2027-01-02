package com.artemchep.keyguard.feature.home.vault.screen.content

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.apple.RecordingClipboardService
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy_fingerprint
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.gpgPublicKeyInfo
import com.artemchep.keyguard.test.gpgPublicSubKeyInfo
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CipherGpgKeyItemsTest {
    private val sshKeyAction = FlatItemAction(
        id = "ssh",
        title = TextHolder.Value("New SSH Key"),
        onClick = {},
    )

    @Test
    fun `only a subkey that SSH can use offers a new SSH Key item`() = runTest {
        val menus = subKeyMenus(
            vault = testCipherContentVaultContext(
                gpgSshKeyActions = mapOf(AUTHENTICATION_FINGERPRINT to sshKeyAction),
            ),
        )

        assertEquals(
            listOf(
                listOf(Res.string.copy_fingerprint.wrap()),
                listOf(Res.string.copy_fingerprint.wrap(), sshKeyAction.title),
            ),
            menus.map { menu -> menu.map { it.title } },
        )
    }

    @Test
    fun `a copy of an item only copies the fingerprint of a subkey, without spaces`() = runTest {
        val clipboard = RecordingClipboardService()
        val menus = subKeyMenus(vault = null, clipboard = clipboard)
        menus.forEach { menu -> menu.single().onClick!!.invoke() }

        assertEquals(
            listOf(ENCRYPTION_FINGERPRINT, AUTHENTICATION_FINGERPRINT),
            clipboard.clips.map { it.value },
        )
    }

    /** The menus of an encryption subkey and of an authentication one. */
    private suspend fun TestScope.subKeyMenus(
        vault: CipherContentVaultContext?,
        clipboard: RecordingClipboardService = RecordingClipboardService(),
    ): List<List<FlatItemAction>> = testCipherContentItems(
        cipher = createSecret(
            id = "cipher-gpg",
            type = DSecret.Type.GpgKey,
            gpgKey = DSecret.GpgKey(publicKeyArmored = "public"),
        ),
        secrecy = CipherContentSecrecy(concealFields = true),
        clipboard = clipboard,
        gpgKeyInfo = gpgPublicKeyInfo(
            fingerprint = "00".repeat(20),
            subKeys = listOf(
                gpgPublicSubKeyInfo(ENCRYPTION_FINGERPRINT, sshKeyType = null),
                gpgPublicSubKeyInfo(AUTHENTICATION_FINGERPRINT),
            ),
        ),
        vault = vault,
        items = RememberStateFlowScope::cipherGpgKeyItems,
    )
        .filterIsInstance<VaultViewItem.Table>()
        .filter { it.id.startsWith("gpg.subKey.") }
        .map { table -> table.dropdown.filterIsInstance<FlatItemAction>() }

    private companion object {
        val ENCRYPTION_FINGERPRINT = "0E".repeat(20)
        val AUTHENTICATION_FINGERPRINT = "0A".repeat(20)
    }
}
