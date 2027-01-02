package com.artemchep.keyguard.feature.detail

import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParseResult
import com.artemchep.keyguard.common.service.crypto.GpgPublicKeyParser
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewState
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.gpgPublicKeyInfo
import com.artemchep.keyguard.test.gpgPublicSubKeyInfo
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class VaultDetailGpgKeyTest {
    private val restricted = DCollection(
        id = "private",
        externalId = null,
        organizationId = null,
        accountId = "account-id",
        revisionDate = TEST_INSTANT,
        name = "private",
        readOnly = true,
        hidePasswords = true,
        hidden = true,
    )

    @Test
    fun onlyAUserWhoSeesAGpgKeyAndCanSaveItemsMayCopyItsAuthenticationKey() = runTest {
        val target = createSecret(
            id = "open",
            type = DSecret.Type.GpgKey,
            collectionIds = setOf(restricted.id),
            gpgKey = DSecret.GpgKey(privateKeyArmored = "private", publicKeyArmored = "public"),
        )
        val key = gpgPublicKeyInfo(
            fingerprint = "00".repeat(20),
            subKeys = listOf(gpgPublicSubKeyInfo("0A".repeat(20))),
        )
        val parser = object : GpgPublicKeyParser {
            override fun parse(armored: String) = GpgPublicKeyParseResult.Success(listOf(key))
        }
        val fixture = DetailTestScope(this, target, gpgPublicKeyParser = parser)
        // A copy does not change the item, so a read-only collection allows it.
        val visible = restricted.copy(hidePasswords = false)
        fixture.collections.value = listOf(visible)
        val states = fixture.vault().filter { it.content is VaultViewState.Content.Cipher }.stateIn(fixture.screen)

        fun VaultViewState.copyActions() = cipher()
            .run { actions + items.filterIsInstance<VaultViewItem.Table>().flatMap { it.dropdown } }
            .filterIsInstance<FlatItemAction>()
            .filter { it.id == "cipher.createSshKeyFromGpgKey" }

        // In the menu of the item and in the one of the subkey.
        val actions = states.first { it.copyActions().isNotEmpty() }.copyActions()
        assertEquals(2, actions.size)

        fixture.collections.value = listOf(restricted)
        states.first { it.copyActions().isEmpty() }
        actions.forEach { it.onClick?.invoke() }
        runCurrent()
        assertTrue(fixture.navigation.intents.isEmpty())

        fixture.collections.value = listOf(visible)
        states.first { it.copyActions().size == 2 }
        fixture.write.value = false
        states.first { it.copyActions().isEmpty() }
    }
}
