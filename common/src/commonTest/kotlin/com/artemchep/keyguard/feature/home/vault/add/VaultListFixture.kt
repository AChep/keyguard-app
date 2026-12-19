package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.VaultVersion
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.editor.DraftFieldScope
import com.artemchep.keyguard.feature.editor.EditorController
import com.artemchep.keyguard.feature.editor.EditorDraft
import com.artemchep.keyguard.feature.editor.RowActions
import com.artemchep.keyguard.feature.editor.RowDescriptor
import com.artemchep.keyguard.feature.editor.model.EditorItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlin.test.assertNotNull

internal class VaultListFixture(
    val scope: AddStateTestScope,
    val form: VaultForm,
    val editor: EditorController<VaultInput, VaultVersion>,
    val updates: MutableStateFlow<EditSource<DSecret, CipherVersion>>,
) {
    lateinit var page: DraftFieldScope
    lateinit var actions: RowActions<DSecret.Field>
    lateinit var items: List<EditorItem>
    val keys get() = page.mutablePersistedFlow("field.keys") { emptyList<RowDescriptor>() }
    val status get() = editor.state.value
    lateinit var read: () -> List<DSecret.Field>?
    val fields get() = assertNotNull(read())
    fun text(index: Int) = (items[index] as EditorItem.CustomField).state.value.let {
        (it as EditorItem.CustomField.State.Text).text
    }

    fun sync(vararg rows: DSecret.Field) {
        val old = updates.value
        updates.value = EditSource(
            old.value.copy(fields = rows.toList()),
            old.version.copy(counter = old.version.counter + 1),
        )
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.openVaultList(
    original: DSecret,
    scope: AddStateTestScope = AddStateTestScope(backgroundScope),
    draft: EditorDraft? = null,
): VaultListFixture {
    val updates = MutableStateFlow(EditSource(original, CipherVersion(original.accountId, original.id, 1L)))
    val form = VaultForm(scope, AddRoute.Args(initialValue = original), draft)
    val editor = form.editor(object : GetCiphers {
        override fun invoke() = flowOf(listOf(original))
        override fun observeForEdit(
            accountId: String,
            id: String,
        ) = updates
    })
    val fixture = VaultListFixture(scope, form, editor, updates)
    scope.screenScope.launch {
        form.pages.collectLatest { page ->
            kotlinx.coroutines.coroutineScope {
                val fields = form.fields(this)
                fixture.page = fields
                val rows = fields.vaultRows(
                    section = VaultSectionRegistry.fields.rows,
                    initial = page.args.initialValue!!.fields,
                    initialType = { "field.text" },
                    confirmationRouteFactory = ConfirmationRouteFactoryDefault,
                    factories = listOf(TextCustomFieldRowFactory()),
                    afterList = {},
                    extra = {
                        fixture.actions = this
                        flowOf(emptyList())
                    },
                )
                fixture.read = rows.capture
                rows.items.collectLatest { items ->
                    fixture.items = items
                    kotlinx.coroutines.coroutineScope {
                        items.filterIsInstance<EditorItem.HasState<*>>().forEach { item ->
                            launch { item.state.collect() }
                        }
                        form.loaded(fields)
                    }
                }
            }
        }
    }
    runCurrent()
    return fixture
}
