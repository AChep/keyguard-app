package com.artemchep.keyguard.feature.editor.benchmark

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.usecase.GetSends
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.editor.acceptSaved
import com.artemchep.keyguard.feature.editor.closeEditor
import com.artemchep.keyguard.feature.editor.editorItem
import com.artemchep.keyguard.feature.editor.editorScreen
import com.artemchep.keyguard.feature.editor.editorWorkload
import com.artemchep.keyguard.feature.editor.refresh
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.VaultListFixture
import com.artemchep.keyguard.feature.home.vault.add.VaultOwnershipData
import com.artemchep.keyguard.feature.home.vault.add.VaultSectionBindings
import com.artemchep.keyguard.feature.home.vault.add.VaultTypeSection
import com.artemchep.keyguard.feature.home.vault.add.openVaultList
import com.artemchep.keyguard.feature.send.add.SendAddRoute
import com.artemchep.keyguard.feature.send.add.SendForm
import com.artemchep.keyguard.feature.send.add.SendOwnershipData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditorBenchmarkTest {
    private val metrics = EditorMeasurements()

    @Test
    fun vault() = editorWorkload {
        for (size in listOf(0, 25, 250)) {
            val item = editorItem(size)
            lateinit var screen: AddStateTestScope
            metrics.measure(
                "vault-open",
                size,
                before = { screen = editorScreen() },
                after = { closeEditor(screen) },
            ) {
                check(openVaultList(item, screen).status.canSave)
            }
            val fixture = openVaultList(item, editorScreen())
            edits(fixture, item)
            refreshes(fixture, item)
            closeEditor(fixture.scope)
        }
    }

    private suspend fun TestScope.edits(
        fixture: VaultListFixture,
        item: DSecret,
    ) {
        val size = item.fields.size
        val form = fixture.form
        metrics.measure("vault-title", size) {
            form.title.onChange("Title $it")
            runCurrent()
            check(fixture.status.dirty && fixture.status.canSave)
        }
        metrics.measure("vault-validation", size) {
            val invalid = it % 2 == 0
            form.title.onChange(if (invalid) "" else "Valid")
            runCurrent()
            check(fixture.status.validation.hasErrors == invalid)
        }
        form.title.onChange("Edited")
        runCurrent()
        if (size > 0) {
            val edit = checkNotNull(fixture.text(size - 1).onChange)
            metrics.measure("vault-last-row", size) {
                edit("Last $it")
                runCurrent()
                check(fixture.status.changes.any { it.elementId == "row-${size - 1}" })
            }
        }
        metrics.measure("vault-dirty-scan", size) {
            check(fixture.page.edits().isEmpty() == (size == 0))
        }
        val bindings = VaultSectionBindings(
            section = VaultTypeSection.Simple(item.type, emptyList()),
            owner = MutableStateFlow(VaultOwnershipData(item.accountId, FolderInfo.None, null, emptySet())),
            tags = { emptyList() },
            fields = fixture.read,
            links = { emptyList() },
            attachments = { emptyList() },
        )
        metrics.measure("vault-save-request", size) {
            val section = checkNotNull(bindings.capture())
            val request = form.capture().request(section, fixture.updates.value.version, form.storedIcon)
            check(request.title == "Edited" && request.fields.size == size)
        }
    }

    private suspend fun TestScope.refreshes(
        fixture: VaultListFixture,
        item: DSecret,
    ) {
        val size = item.fields.size
        metrics.measure("vault-rebase", size) {
            fixture.refresh(item.copy(notes = "Peer $it"))
            runCurrent()
            check(fixture.status.review == null && fixture.status.dirty)
        }
        metrics.measure(
            "vault-review",
            size,
            before = {
                fixture.form.title.onChange("Mine $it")
                runCurrent()
            },
        ) {
            fixture.refresh(item.copy(name = "Peer $it"))
            runCurrent()
            fixture.editor.acceptSaved()
            runCurrent()
            check(fixture.form.title.sink.value.text == "Peer $it")
        }
        if (size > 1) {
            val page = fixture.page
            val reversed = item.copy(fields = item.fields.reversed())
            metrics.measure("vault-peer-reorder", size) {
                fixture.refresh(if (it % 2 == 0) reversed else item)
                runCurrent()
                check(fixture.page === page && fixture.status.canSave && fixture.status.dirty)
            }
            val local = fixture.fields.single { it.elementId.value == "row-${size - 1}" }
            check(local.value?.startsWith("Last ") == true)
        }
    }

    @Test
    fun send() = editorWorkload {
        val screen = editorScreen()
        val args = SendAddRoute.Args(DSend.Type.Text, name = "Send", text = "Sample")
        val form = SendForm(screen, args, MutableStateFlow(SendOwnershipData("account")))
        val editor = form.editor(object : GetSends {
            override fun invoke() = flowOf(emptyList<DSend>())
        })
        runCurrent()
        metrics.measure("send-validate-limit", 0) {
            val invalid = it % 2 == 0
            form.limit.onChange(if (invalid) "no" else "50")
            runCurrent()
            check(editor.state.value.validation.hasErrors == invalid)
        }
        val validate = form.validator()
        val input = form.capture()
        metrics.measure("send-validate-snapshot", 0) {
            check(validate(input).hasErrors == input.limit.equals("no"))
        }
        closeEditor(screen)
    }
}
