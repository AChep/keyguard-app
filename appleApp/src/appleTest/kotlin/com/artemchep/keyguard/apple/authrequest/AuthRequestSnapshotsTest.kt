package com.artemchep.keyguard.apple.authrequest

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import com.artemchep.keyguard.apple.model.VaultAlertSeverity
import com.artemchep.keyguard.apple.model.VaultItemKind
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.authrequest.AuthRequestDeviceKind
import com.artemchep.keyguard.feature.authrequest.AuthRequestItem
import com.artemchep.keyguard.feature.authrequest.AuthRequestState
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class AuthRequestSnapshotsTest {
    @Test
    fun `loading state is not loaded and offers no reload`() = runTest {
        val handlers = mutableMapOf<String, () -> Unit>()
        val snapshot = AuthRequestState().toSnapshot(LeContext(), handlers)
        assertEquals(AuthRequestScreenSnapshot.empty, snapshot)
        assertTrue(handlers.isEmpty())
    }

    @Test
    fun `reload is offered with its running state`() = runTest {
        var reloads = 0
        val handlers = mutableMapOf<String, () -> Unit>()
        val snapshot = AuthRequestState(
            items = Loadable.Ok(persistentListOf()),
            reloading = true,
            onReload = { reloads++ },
        ).toSnapshot(LeContext(), handlers)
        assertTrue(snapshot.loaded)
        assertTrue(snapshot.reloading)
        assertTrue(snapshot.rows.isEmpty())
        handlers.getValue(assertNotNull(snapshot.reloadActionId)).invoke()
        assertEquals(1, reloads)
    }

    @Test
    fun `request carries its device and opens its details`() = runTest {
        var clicks = 0
        val row = project(
            AuthRequestItem.Request(
                id = "request.1",
                deviceKind = AuthRequestDeviceKind.MACOS,
                device = "macOS",
                fingerprint = "alpha-bravo-charlie",
                ipAddress = "203.0.113.7",
                creationDate = Instant.fromEpochMilliseconds(1_700_000_000_000L),
                shapeState = ShapeState.START,
                onClick = { clicks++ },
            ),
        ) { handlers -> handlers.getValue(assertNotNull(single().clickActionId)).invoke() }.single()
        assertEquals(AuthRequestRowKind.REQUEST, row.kind)
        assertEquals("request.1", row.id)
        assertEquals(AuthRequestDeviceKind.MACOS, row.deviceKind)
        assertEquals("macOS", row.title)
        assertEquals("alpha-bravo-charlie", row.fingerprint)
        assertEquals("203.0.113.7", row.ipAddress)
        assertEquals(1_700_000_000_000L, row.creationDateMs)
        assertEquals(1, clicks)
    }

    @Test
    fun `field keeps its value and optional text`() = runTest {
        val row = project(
            AuthRequestItem.Field(
                id = "account",
                icon = Icons.Outlined.AccountCircle,
                title = "Account",
                value = "user@example.com",
                text = "vault.example.com",
                shapeState = ShapeState.ALL,
            ),
        ).single()
        assertEquals(AuthRequestRowKind.FIELD, row.kind)
        assertEquals("account", row.id)
        assertEquals("Account", row.title)
        assertEquals("user@example.com", row.text)
        assertEquals("vault.example.com", row.subtitle)
    }

    @Test
    fun `notes map their type to a severity and the hint stays plain`() = runTest {
        val types = listOf(
            SimpleNote.Type.ERROR,
            SimpleNote.Type.WARNING,
            SimpleNote.Type.INFO,
            SimpleNote.Type.OK,
        )
        val notes = types.mapIndexed { index, type ->
            AuthRequestItem.Note(id = "note.$index", text = "Note $index", type = type)
        }
        val hint = AuthRequestItem.Hint(id = "hint", text = "Hint")
        val rows = project(*notes.toTypedArray(), hint)
        assertEquals(
            List(types.size) { AuthRequestRowKind.NOTE } + AuthRequestRowKind.HINT,
            rows.map { it.kind },
        )
        assertEquals(List(types.size) { "Note $it" } + "Hint", rows.map { it.text })
        assertEquals(
            listOf(
                VaultAlertSeverity.ERROR,
                VaultAlertSeverity.WARNING,
                VaultAlertSeverity.INFO,
                VaultAlertSeverity.INFO,
                null,
            ),
            rows.map { it.severity },
        )
    }

    @Test
    fun `actions carry their busy flags expiration and answers`() = runTest {
        val answers = mutableListOf<String>()
        val row = project(
            AuthRequestItem.Actions(
                id = "actions",
                denyText = "Deny",
                confirmText = "Confirm",
                expirationDate = Instant.fromEpochMilliseconds(1_700_000_900_000L),
                denying = false,
                confirming = true,
                onDeny = { answers += "deny" },
                onConfirm = { answers += "confirm" },
            ),
        ) { handlers ->
            val actions = single()
            handlers.getValue(assertNotNull(actions.denyActionId)).invoke()
            handlers.getValue(assertNotNull(actions.confirmActionId)).invoke()
        }.single()
        assertEquals(AuthRequestRowKind.ACTIONS, row.kind)
        assertEquals("Deny", row.denyText)
        assertEquals("Confirm", row.confirmText)
        assertEquals(1_700_000_900_000L, row.expirationDateMs)
        assertFalse(row.denying)
        assertTrue(row.confirming)
        assertEquals(listOf("deny", "confirm"), answers)
    }

    @Test
    fun `table and fingerprint become vault item rows with their actions`() = runTest {
        var copied = 0
        val rows = project(
            AuthRequestItem.Table(
                id = "details",
                table = VaultViewItem.Table(
                    id = "details",
                    rows = listOf(
                        VaultViewItem.Table.Row(title = "Device", value = "macOS"),
                        VaultViewItem.Table.Row(title = "IP address", value = "203.0.113.7"),
                    ),
                ),
            ),
            AuthRequestItem.Section(id = "section"),
            AuthRequestItem.Fingerprint(
                id = "fingerprint",
                value = VaultViewItem.Value(
                    id = "fingerprint",
                    title = "Fingerprint phrase",
                    value = "alpha-bravo-charlie",
                    monospace = true,
                    colorize = true,
                    dropdown = listOf(
                        FlatItemAction(
                            id = "copy",
                            title = TextHolder.Value("Copy"),
                            type = FlatItemAction.Type.COPY,
                            onClick = { copied++ },
                        ),
                    ),
                ),
            ),
        ) { handlers ->
            val action = last().vaultItem?.actions?.single()
            handlers.getValue(assertNotNull(action).id).invoke()
        }
        assertEquals(
            listOf(
                AuthRequestRowKind.VAULT_ITEM,
                AuthRequestRowKind.VAULT_ITEM,
                AuthRequestRowKind.SECTION,
                AuthRequestRowKind.VAULT_ITEM,
            ),
            rows.map { it.kind },
        )
        // Each row has the id of its own vault item, so the ids stay unique.
        assertEquals(rows.map { it.id }.distinct(), rows.map { it.id })
        assertEquals(listOf("macOS", "203.0.113.7"), rows.take(2).map { it.vaultItem?.text })
        assertNull(rows[2].vaultItem)
        val phrase = assertNotNull(rows.last().vaultItem)
        assertEquals(VaultItemKind.VALUE, phrase.kind)
        assertEquals("alpha-bravo-charlie", phrase.text)
        assertTrue(phrase.monospace)
        assertTrue(phrase.colorize)
        assertTrue(phrase.actions.single().isCopy)
        assertEquals(1, copied)
    }

    /** Projects the [items], then runs [act] with the registered handlers. */
    private suspend fun project(
        vararg items: AuthRequestItem,
        act: List<AuthRequestRowSnapshot>.(Map<String, () -> Unit>) -> Unit = {},
    ): List<AuthRequestRowSnapshot> {
        val handlers = mutableMapOf<String, () -> Unit>()
        val snapshot = AuthRequestState(
            items = Loadable.Ok(items.toList().toImmutableList()),
        ).toSnapshot(LeContext(), handlers)
        assertTrue(snapshot.loaded)
        assertNull(snapshot.reloadActionId)
        snapshot.rows.act(handlers)
        return snapshot.rows
    }
}
