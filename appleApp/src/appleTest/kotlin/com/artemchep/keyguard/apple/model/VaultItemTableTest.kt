package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VaultItemTableTest {
    @Test
    fun theMenuOfATableOpensFromItsFirstRow() = runTest {
        val invoked = mutableListOf<String>()
        fun table(id: String) = VaultViewItem.Table(
            id = id,
            title = "Subkey",
            rows = listOf(
                VaultViewItem.Table.Row(title = "Fingerprint", value = id),
                VaultViewItem.Table.Row(title = "Algorithm", value = "Ed25519"),
            ),
            dropdown = listOf(
                FlatItemAction(
                    id = "copyFingerprint",
                    title = TextHolder.Value("Copy fingerprint"),
                    type = FlatItemAction.Type.COPY,
                    onClick = { invoked += id },
                ),
                ContextItem.Section(),
                FlatItemAction(
                    id = "createSshKey",
                    title = TextHolder.Value("Create new SSH Key item"),
                    onClick = { invoked += "$id:ssh" },
                ),
            ),
        )
        val handlers = mutableMapOf<String, () -> Unit>()
        val rows = buildVaultItemSnapshots(
            items = listOf(table("first"), table("second")),
            leContext = LeContext(),
            actionHandlers = handlers,
        )

        assertEquals(listOf(0, 2, 0, 0, 2, 0), rows.map { it.actions.size })
        val (copy, create) = rows[4].actions
        assertTrue(copy.isCopy)
        assertEquals("Create new SSH Key item", create.title)
        // The tables share the action ids, yet each keeps its own actions.
        handlers.getValue(copy.id).invoke()
        handlers.getValue(create.id).invoke()
        assertEquals(listOf("second", "second:ssh"), invoked)
    }
}
