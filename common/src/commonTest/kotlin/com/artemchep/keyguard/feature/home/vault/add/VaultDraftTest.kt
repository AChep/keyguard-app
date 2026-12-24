package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.service.editor.DraftTarget
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.DraftPayload
import com.artemchep.keyguard.feature.editor.DraftRows
import com.artemchep.keyguard.feature.editor.RowDescriptor
import com.artemchep.keyguard.test.createSecret
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultDraftTest {
    private val original = createSecret("id", name = "Original").copy(
        login = DSecret.Login(password = "untouched-password", username = "username"),
    )

    @Test
    fun onlyBlankNewVaultItemsAutomaticallyRestoreDrafts() {
        val login = AddRoute.Args(type = DSecret.Type.Login)
        for (type in DSecret.Type.entries) {
            val supported = type != DSecret.Type.Environment && type != DSecret.Type.None
            val target = if (supported) DraftTarget("account", type.name) else null
            assertEquals(target, login.copy(type = type).draftTarget("account"))
        }
        assertNull(login.draftTarget(null))
        assertNull(login.copy(initialValue = original, ownershipRo = false).draftTarget("account"))
        assertNull(login.copy(merge = AddRoute.Args.Merge(listOf(original))).draftTarget("account"))
        val prefilled = DraftTarget("account", "Login", prefilled = true)
        assertEquals(prefilled, login.copy(password = "generated").draftTarget("account"))
        val autofill = AddRoute.Args.Autofill(webDomain = "example.com")
        assertEquals(prefilled, login.copy(autofill = autofill).draftTarget("account"))
    }

    @Test
    fun recoveryDoesNotDuplicateBaselineSecretsOrTrustUnrelatedVersions() {
        val input = original.editorInput(original).copy(title = "draft")
        val groups = setOf("title")
        val scalars = listOf(VaultScalars.title)
        val draft = DraftPayload(3, groups, emptySet(), input.draftValues(groups, emptyMap(), scalars))
        val encoded = Json.encodeToString(draft)
        assertFalse("untouched-password" in encoded)
        assertFalse("username" in encoded)
        assertFalse("Original" in encoded)
        assertEquals(groups, draft.verify(null).unverified)
        assertEquals(groups, draft.verify(4).unverified)
        assertTrue(draft.verify(3).unverified.isEmpty())
        val latest = original.copy(login = DSecret.Login(password = "new password")).editorInput(original)
        val restored = latest.withDraft(Json.decodeFromString<DraftPayload>(encoded).values, scalars)
        assertEquals("draft", restored.title)
        assertEquals("new password", restored.password)
    }

    @Test
    fun restoresRowDescriptorsFromExistingVaultDrafts() {
        val encoded = """[{"key":"field.items.local","type":"field.boolean"}]"""
        val values = mapOf("details.field.keys" to encoded)
        val restored = decodeVaultSection(values)
        assertEquals(listOf(RowDescriptor("field.items.local", "field.boolean")), restored["field.keys"])
        assertEquals(values, original.editorInput(original).draftValues(setOf("details"), restored, emptyList()))
    }

    @Test
    fun persistedListEditsIncludeNewMembersAndLeaveCleanRowsOut() = runTest {
        val fields = DraftFieldScope(AddStateTestScope(backgroundScope), backgroundScope, emptySet(), "")
        val existing = RowDescriptor("field.initial.0", "field.text")
        val added = RowDescriptor("field.items.local", "field.text")
        val rows = listOf(existing)
        fields.registerRows(DraftRows("field", rows, listOf(null)))
        fields.mutablePersistedFlow("field.keys") { rows }.value = rows + added
        fields.textFieldHandle("${existing.key}.text", "unchanged")
        fields.textFieldHandle("${added.key}.text", "new")
        fields.mutablePersistedFlow("${added.key}.conceal") { true }
        fields.mutablePersistedFlow("tag.items") { listOf("first") }.value = listOf("two")
        fields.mutablePersistedFlow("uri.initial.0.match_detection") { MatchDetection.Default }.value =
            MatchDetection.Never
        val input = original.editorInput(original)
        val values = input.draftValues(setOf("details"), fields.checkpoint(fields.edits()), emptyList())
        assertFalse("unchanged" in values.values)
        val restored = decodeVaultSection(values)
        val page = DraftFieldScope(AddStateTestScope(backgroundScope), backgroundScope, emptySet(), "", restored)
        assertEquals(rows + added, page.mutablePersistedFlow("field.keys") { rows }.value)
        assertEquals("new", page.textFieldHandle("${added.key}.text").sink.value.text)
        assertTrue(page.mutablePersistedFlow("${added.key}.conceal") { false }.value)
        assertEquals(listOf("two"), page.mutablePersistedFlow("tag.items") { emptyList<String>() }.value)
        assertEquals(MatchDetection.Never, restored["uri.initial.0.match_detection"])
        assertNull(restored["${existing.key}.text"])
    }

    @Test
    fun typedControlsRestoreTheirOriginalValuesAndRejectUnrecognizedControls() {
        val controls = mapOf(
            "field.initial.0.check" to true,
            "field.initial.1.linked_id" to DSecret.Field.LinkedId.entries.first(),
            "uri.initial.0.match_detection" to MatchDetection.Never,
            "tag.items" to listOf("one", "two"),
            "sshKey.certificate" to "certificate",
        )
        val values = original.editorInput(original).draftValues(setOf("details"), controls, emptyList())
        assertEquals(controls, decodeVaultSection(values))
        assertFailsWith<IllegalArgumentException> {
            decodeVaultSection(values + ("details.field.initial.0.unknown" to "true"))
        }
        assertFailsWith<IllegalArgumentException> {
            decodeVaultSection(values + ("details.field.initial.0.check" to "invalid"))
        }
    }

    @Test
    fun everyTypeSpecificScalarRoundTripsIndependently() {
        for (type in DSecret.Type.entries) {
            val fields = vaultFields(type)
            if (fields.isEmpty()) continue
            val item = original.copy(type = type)
            val initial = item.editorInput(item)
            val inputs = fields.map { it.input }
            assertEquals(inputs.size, inputs.distinctBy { it.id }.size)
            for (field in fields) {
                val changed = initial.copy(fields = initial.fields + (field to "edited"))
                val values = changed.draftValues(setOf(field.id), emptyMap(), inputs)
                assertEquals(mapOf(field.id to "edited"), values)
                assertEquals(changed, initial.withDraft(values, inputs))
            }
        }
    }

    @Test
    fun ownershipRoundTripsAllFolderSelections() = runTest {
        val fields = DraftFieldScope(AddStateTestScope(backgroundScope), backgroundScope, emptySet(), "")
        val owner = VaultOwnershipData("account", FolderInfo.Id("original"), null, emptySet())
        val sink = fields.mutablePersistedFlow("ownership") { owner }
        for (folder in listOf(FolderInfo.None, FolderInfo.Id("other"), FolderInfo.New("new"))) {
            sink.value = owner.copy(folder = folder)
            val values = original.editorInput(original).draftValues(
                setOf("details"),
                fields.checkpoint(fields.edits()),
                emptyList(),
            )
            assertEquals(sink.value, decodeVaultSection(values)["ownership"])
        }
    }

    @Test
    fun temporaryFileReferencesAreNotRestoredAsUsableAttachments() {
        val key = "attachment.items.temp"
        val existing = RowDescriptor("attachment.initial.0", "attachment")
        val values = original.editorInput(original).draftValues(
            setOf("details"),
            mapOf(
                "attachment.keys" to listOf(existing, RowDescriptor(key, "attachment")),
                "$key.identity" to "file:///temporary",
            ),
            emptyList(),
        )
        assertEquals(listOf(existing), decodeVaultSection(values)["attachment.keys"])
        assertFalse("file:///temporary" in values.values)
    }
}
