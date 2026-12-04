package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.Composable
import arrow.core.partially1
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.common.service.clipboard.ClipboardService
import com.artemchep.keyguard.common.usecase.CipherRemovePasswordHistory
import com.artemchep.keyguard.common.usecase.CipherRemovePasswordHistoryById
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.usecase.GetAccounts
import com.artemchep.keyguard.common.usecase.GetCanWrite
import com.artemchep.keyguard.common.usecase.GetCiphers
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.home.vault.collections.CollectionsState
import com.artemchep.keyguard.feature.home.vault.model.VaultPasswordHistoryItem
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.passwordleak.PasswordLeakRoute
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.deselect
import com.artemchep.keyguard.ui.selection.removeMissingSelection
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
fun vaultViewPasswordHistoryScreenState(
    itemId: String,
) = with(currentKoinScope()) {
    vaultViewPasswordHistoryScreenState(
        getCanWrite = get(),
        getAccounts = get(),
        getCiphers = get(),
        cipherRemovePasswordHistory = get(),
        cipherRemovePasswordHistoryById = get(),
        clipboardService = get(),
        dateFormatter = get(),
        confirmationRouteFactory = get(),
        itemId = itemId,
    )
}

@Composable
fun vaultViewPasswordHistoryScreenState(
    getCanWrite: GetCanWrite,
    getAccounts: GetAccounts,
    getCiphers: GetCiphers,
    cipherRemovePasswordHistory: CipherRemovePasswordHistory,
    cipherRemovePasswordHistoryById: CipherRemovePasswordHistoryById,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    itemId: String,
) = produceScreenState(
    key = "vault_password_history",
    initial = VaultViewPasswordHistoryState(),
    args = arrayOf(
        getAccounts,
        getCiphers,
        cipherRemovePasswordHistory,
        cipherRemovePasswordHistoryById,
        clipboardService,
        dateFormatter,
        itemId,
    ),
) {
    vaultViewPasswordHistoryScreenStateProducer(
        getCanWrite = getCanWrite,
        getAccounts = getAccounts,
        getCiphers = getCiphers,
        cipherRemovePasswordHistory = cipherRemovePasswordHistory,
        cipherRemovePasswordHistoryById = cipherRemovePasswordHistoryById,
        clipboardService = clipboardService,
        dateFormatter = dateFormatter,
        confirmationRouteFactory = confirmationRouteFactory,
        itemId = itemId,
    )
}

suspend fun RememberStateFlowScope.vaultViewPasswordHistoryScreenStateProducer(
    getCanWrite: GetCanWrite,
    getAccounts: GetAccounts,
    getCiphers: GetCiphers,
    cipherRemovePasswordHistory: CipherRemovePasswordHistory,
    cipherRemovePasswordHistoryById: CipherRemovePasswordHistoryById,
    clipboardService: ClipboardService,
    dateFormatter: DateFormatter,
    confirmationRouteFactory: ConfirmationRouteFactory,
    itemId: String,
): Flow<VaultViewPasswordHistoryState> {
    val selectionHandle = selectionHandle("selection")
    val copyFactory = copier()

    val secretFlow = getCiphers()
        .map { secrets ->
            secrets
                .firstOrNull { it.id == itemId }
        }
        .distinctUntilChanged()

    val itemsRawFlow = secretFlow
        .map { secretOrNull ->
            secretOrNull
                ?.passwordHistory
                .orEmpty()
        }
        .distinctUntilChanged()
        .shareInScreenScope()
    selectionHandle.removeMissingSelection(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
    ) { it.id }

    suspend fun onDeleteByItems(
        items: List<DSecret.Login.PasswordHistory>,
    ) {
        val title = if (items.size > 1) {
            translate(Res.string.passwordhistory_delete_many_confirmation_title)
        } else {
            translate(Res.string.passwordhistory_delete_one_confirmation_title)
        }
        val message = items
            .joinToString(separator = "\n") { it.password }
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.Outlined.Delete),
            title = title,
            message = message,
        ) {
            val ids = items
                .map { it.id }
            cipherRemovePasswordHistoryById(
                itemId,
                ids,
            ).launchIn(appScope)
        }
        navigate(intent)
    }

    suspend fun onDeleteAll() {
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.Outlined.Delete),
            title = translate(Res.string.passwordhistory_clear_history_confirmation_title),
            message = translate(Res.string.passwordhistory_clear_history_confirmation_text),
        ) {
            cipherRemovePasswordHistory(
                itemId,
            ).launchIn(appScope)
        }
        navigate(intent)
    }

    val selectionFlow = combine(
        itemsRawFlow,
        selectionHandle.idsFlow,
    ) { items, selectedItemIds ->
        val selectedItems = items
            .filter { it.id in selectedItemIds }
        items to selectedItems
    }
        .combine(getCanWrite()) { (allItems, selectedItems), canWrite ->
            if (selectedItems.isEmpty()) {
                return@combine null
            }

            val actions = buildContextItems {
                section {
                    this += FlatItemAction(
                        id = "passwordHistory.selection.remove",
                        leading = icon(Icons.Outlined.Delete),
                        title = Res.string.remove_from_history.wrap(),
                        danger = true,
                        onClick = onClick {
                            onDeleteByItems(selectedItems)
                        },
                    )
                }
            }
            Selection(
                count = selectedItems.size,
                actions = actions,
                onSelectAll = if (selectedItems.size < allItems.size) {
                    val allIds = allItems
                        .asSequence()
                        .mapNotNull { it.id }
                        .toSet()
                    selectionHandle::setSelection
                        .partially1(allIds)
                } else {
                    null
                },
                onClear = selectionHandle::clearSelection,
                items = {
                    selectedItems
                        // The same order as the list.
                        .sortedByDescending { it.lastUsedDate }
                        .map {
                            SelectionItem(
                                key = it.id,
                                title = it.password,
                                text = it.lastUsedDate
                                    ?.let(dateFormatter::formatDateTime),
                            )
                        }
                        .toPersistentList()
                },
                onDeselect = selectionHandle::deselect,
            )
        }

    val itemsFlow = itemsRawFlow
        .map { passwordHistory ->
            passwordHistory
                .sortedByDescending { it.lastUsedDate }
                .map { password ->
                    val date = password.lastUsedDate
                        ?.let(dateFormatter::formatDateTime)
                    TempPasswordHistory(
                        src = password,
                        date = date,
                        actions = buildContextItems {
                            section {
                                this += copyFactory.FlatItemAction(
                                    id = "passwordHistory.item.${password.id}.copy",
                                    title = Res.string.copy_password.wrap(),
                                    value = password.password,
                                    type = CopyText.Type.PASSWORD,
                                )
                                val items = listOf(
                                    password,
                                )
                                this += FlatItemAction(
                                    id = "passwordHistory.item.${password.id}.remove",
                                    leading = icon(Icons.Outlined.Delete),
                                    title = Res.string.remove_from_history.wrap(),
                                    danger = true,
                                    onClick = onClick {
                                        onDeleteByItems(items)
                                    },
                                )
                            }
                            section {
                                this += LargeTypeRoute.showInLargeTypeActionOrNull(
                                    translator = this@vaultViewPasswordHistoryScreenStateProducer,
                                    text = password.password,
                                    colorize = true,
                                    navigate = ::navigate,
                                )
                                this += LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                                    translator = this@vaultViewPasswordHistoryScreenStateProducer,
                                    text = password.password,
                                    colorize = true,
                                    navigate = ::navigate,
                                )
                            }
                            section {
                                this += PasswordLeakRoute.checkBreachesPasswordAction(
                                    translator = this@vaultViewPasswordHistoryScreenStateProducer,
                                    password = password.password,
                                    navigate = ::navigate,
                                )
                            }
                        },
                    )
                }
        }
        .combine(selectionHandle.idsFlow) { passwords, ids ->
            val selectionMode = ids.isNotEmpty()
            val items = passwords
                .asSequence()
                .map { passwordWrapper ->
                    val password = passwordWrapper.src
                    val selected = password.id in ids
                    val onToggle = selectionHandle::toggleSelection
                        .partially1(password.id)
                    VaultPasswordHistoryItem.Value(
                        id = password.id,
                        date = passwordWrapper.date,
                        value = password.password,
                        dropdown = passwordWrapper.actions,
                        monospace = true,
                        selected = selected,
                        selecting = selectionMode,
                        onClick = onToggle.takeIf { selectionMode },
                        onLongClick = onToggle.takeUnless { selectionMode },
                    )
                }
                .toPersistentList()
            val itemsReShaped = items
                .mapListShape()
                .toImmutableList()
            itemsReShaped
        }

    val actionsFlow = flowOf(
        persistentListOf(
            FlatItemAction(
                id = "passwordHistory.clearHistory",
                icon = Icons.Outlined.Delete,
                title = Res.string.passwordhistory_clear_history_title.wrap(),
                danger = true,
                onClick = onClick {
                    onDeleteAll()
                },
            ),
        ),
    )

    return combine(
        secretFlow,
        itemsFlow,
        actionsFlow,
        selectionFlow,
    ) { secretOrNull, items, actions, selection ->
        val content = when (secretOrNull) {
            null -> VaultViewPasswordHistoryState.Content.NotFound
            else -> VaultViewPasswordHistoryState.Content.Cipher(
                data = secretOrNull,
                selection = selection,
                items = items,
                actions = actions,
            )
        }
        VaultViewPasswordHistoryState(
            content = content,
        )
    }
}

private data class TempPasswordHistory(
    val src: DSecret.Login.PasswordHistory,
    val actions: List<ContextItem>,
    val date: String?,
)
