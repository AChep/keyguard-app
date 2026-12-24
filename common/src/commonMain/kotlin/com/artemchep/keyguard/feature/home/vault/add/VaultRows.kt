package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.map
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.editor.RepeatableRows
import com.artemchep.keyguard.feature.editor.RowActions
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.RowType
import com.artemchep.keyguard.feature.editor.buildAddRowActions
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.repeatableRows
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerResult
import com.artemchep.keyguard.feature.home.vault.link.CipherLinkPickerRoute
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

internal suspend fun <T, Argument> RememberStateFlowScope.vaultRows(
    section: VaultRowDefinition<Argument>,
    initial: List<Argument>,
    initialType: (Argument) -> String,
    baselineSize: Int? = null,
    confirmationRouteFactory: ConfirmationRouteFactory,
    factories: List<RowFactory<T, Argument>>,
    afterList: suspend MutableList<EditorItem>.() -> Unit,
    extra: suspend RowActions<Argument>.() -> Flow<List<EditorItem>> = {
        flowOf(emptyList())
    },
): RepeatableRows<EditorItem, Argument> where T : EditorItem, T : EditorItem.HasOptions<T> = repeatableRows(
    scope = section.id,
    actionPrefix = "addItem",
    initial = initial,
    initialType = initialType,
    elementId = section.elementId,
    keyByElementId = section.keyed,
    baselineSize = baselineSize ?: initial.size,
    factories = factories,
    confirmationRouteFactory = confirmationRouteFactory,
    decorate = { item, actions ->
        item.withOptions((item.options + actions).toImmutableList())
    },
    afterList = afterList,
    extra = extra,
)

/**
 * Unlike the other lists, a link can not start out empty: the user has to
 * pick the cipher to link to first, so the add item opens the picker
 * instead of appending a blank entry.
 */
internal fun RowActions<DSecret.Link>.cipherLinkAddItem(
    scope: RememberStateFlowScope,
    accountIdFlow: Flow<String?>,
    excludedCipherId: String?,
): Flow<List<EditorItem>> {
    val rowActions = this
    return accountIdFlow
        .map { accountId ->
            if (accountId == null) {
                return@map emptyList() // hide add item
            }

            val actions = buildEditorActions {
                this += EditorAction(
                    id = "addItem.link.add",
                    icon = EditorActionIcon.Link,
                    title = scope.translate(Res.string.cipher_link_picker_action),
                    onClick = {
                        val pickerRoute = CipherLinkPickerRoute(
                            args = CipherLinkPickerRoute.Args(
                                accountId = accountId,
                                excludedCipherId = excludedCipherId,
                            ),
                        )
                        val route = with(scope) {
                            registerRouteResultReceiver(pickerRoute) { result ->
                                if (result is CipherLinkPickerResult.Confirm) {
                                    rowActions.add(
                                        type = "link",
                                        arg = DSecret.Link(
                                            remoteCipherId = result.link.remoteCipherId,
                                        ),
                                    )
                                }
                            }
                        }
                        scope.navigate(NavigationIntent.NavigateToRoute(route))
                    },
                )
            }
            listOf(
                EditorItem.AddRow(
                    id = "link.add",
                    text = scope.translate(Res.string.list_add),
                    actions = actions,
                ),
            )
        }
}

internal fun <Argument> RowActions<Argument>.addRowItem(
    translator: TranslatorScope,
    scope: String,
    typesFlow: Flow<List<RowType>>,
): Flow<List<EditorItem>> = buildAddRowActions(typesFlow, "addItem.$scope.add") { actions ->
    EditorItem.AddRow(id = "$scope.add", text = translator.translate(Res.string.list_add), actions = actions)
}
