package com.artemchep.keyguard.feature.generator.emailrelay

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CopyAll
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import arrow.core.partially1
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.DGeneratorEmailRelay
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.relays.EmailRelayRegistry
import com.artemchep.keyguard.common.service.relays.api.EmailRelay
import com.artemchep.keyguard.common.usecase.AddEmailRelay
import com.artemchep.keyguard.common.usecase.GetEmailRelays
import com.artemchep.keyguard.common.usecase.RemoveEmailRelayById
import com.artemchep.keyguard.common.util.StringComparatorIgnoreCase
import com.artemchep.keyguard.common.util.flow.persistingStateIn
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.SelectableItemStateRaw
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.confirmation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.generator.history.mapLatestScoped
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.Selection
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.IconBoxContainer
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.deselect
import com.artemchep.keyguard.ui.selection.removeMissingSelection
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlin.time.Clock
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.jetbrains.compose.resources.painterResource
import org.koin.compose.currentKoinScope
import com.artemchep.keyguard.ui.theme.toColor

private class EmailRelayListUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun produceEmailRelayListState(
) = with(currentKoinScope()) {
    produceEmailRelayListState(
        emailRelays = get<EmailRelayRegistry>().values,
        confirmationRouteFactory = get(),
        addEmailRelay = get(),
        removeEmailRelayById = get(),
        getEmailRelays = get(),
    )
}

@Composable
fun produceEmailRelayListState(
    emailRelays: List<EmailRelay>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    addEmailRelay: AddEmailRelay,
    removeEmailRelayById: RemoveEmailRelayById,
    getEmailRelays: GetEmailRelays,
): Loadable<EmailRelayListState> = produceScreenState(
    key = "emailrelay_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    emailRelayListStateProducer(
        emailRelays = emailRelays,
        confirmationRouteFactory = confirmationRouteFactory,
        addEmailRelay = addEmailRelay,
        removeEmailRelayById = removeEmailRelayById,
        getEmailRelays = getEmailRelays,
    )
}

suspend fun RememberStateFlowScope.emailRelayListStateProducer(
    emailRelays: List<EmailRelay>,
    confirmationRouteFactory: ConfirmationRouteFactory,
    addEmailRelay: AddEmailRelay,
    removeEmailRelayById: RemoveEmailRelayById,
    getEmailRelays: GetEmailRelays,
): Flow<Loadable<EmailRelayListState>> {
    val selectionHandle = selectionHandle("selection")

    suspend fun onEdit(model: EmailRelay, entity: DGeneratorEmailRelay?) {
        val keyName = "name"

        val items2 = model
            .schema
            .map { emailRelay ->
                val itemKey = emailRelay.key
                val itemValue = entity?.data?.get(itemKey).orEmpty()
                ConfirmationRoute.Args.Item.StringItem(
                    key = itemKey,
                    value = itemValue,
                    title = translate(emailRelay.value.title),
                    hint = emailRelay.value.hint?.let { translate(it) },
                    description = emailRelay.value.description?.let { translate(it) },
                    type = emailRelay.value.type,
                    canBeEmpty = emailRelay.value.canBeEmpty,
                )
            }
            .let {
                val out = mutableListOf<ConfirmationRoute.Args.Item<*>>()
                out += ConfirmationRoute.Args.Item.StringItem(
                    key = keyName,
                    value = entity?.name
                        ?: model.name,
                    title = translate(Res.string.generic_name),
                )
                out += it
                out
            }
        val route = confirmationRouteFactory.registerRouteResultReceiver(
            args = ConfirmationRoute.Args(
                icon = {
                    IconBoxContainer(
                        main = {
                            val resource = model.iconRes
                                ?: return@IconBoxContainer
                            Image(
                                modifier = Modifier
                                    .size(24.dp),
                                painter = painterResource(resource),
                                contentDescription = null,
                            )
                        },
                        secondary = {
                            Icon(
                                imageVector = if (entity != null) {
                                    Icons.Outlined.Edit
                                } else {
                                    Icons.Outlined.Add
                                },
                                contentDescription = null,
                            )
                        },
                    )
                },
                title = model.name,
                subtitle = translate(Res.string.emailrelay_integration_title),
                items = items2,
                docUrl = model.docUrl,
            ),
        ) { result ->
            if (result is ConfirmationResult.Confirm) {
                val name = result.data[keyName] as? String
                    ?: return@registerRouteResultReceiver
                val createdAt = Clock.System.now()
                val data = model
                    .schema
                    .mapNotNull { entry ->
                        val value = result.data[entry.key] as? String
                            ?: return@mapNotNull null
                        entry.key to value
                    }
                    .toMap()
                    .toPersistentMap()
                val model = DGeneratorEmailRelay(
                    id = entity?.id,
                    name = name,
                    type = model.type,
                    data = data,
                    createdDate = createdAt,
                )
                addEmailRelay(model)
                    .launchIn(appScope)
            }
        }
        val intent = NavigationIntent.NavigateToRoute(route)
        navigate(intent)
    }

    suspend fun onNew(model: EmailRelay) = onEdit(model, null)

    suspend fun onDuplicate(entity: DGeneratorEmailRelay) {
        val createdAt = Clock.System.now()
        val model = entity.copy(
            id = null,
            createdDate = createdAt,
        )
        addEmailRelay(model)
            .launchIn(appScope)
    }

    suspend fun onDeleteByItems(
        items: List<DGeneratorEmailRelay>,
    ) {
        val title = if (items.size > 1) {
            translate(Res.string.emailrelay_delete_many_confirmation_title)
        } else {
            translate(Res.string.emailrelay_delete_one_confirmation_title)
        }
        val message = items
            .joinToString(separator = "\n") { it.name }
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.Outlined.Delete),
            title = title,
            message = message,
        ) {
            val ids = items
                .mapNotNull { it.id }
                .toSet()
            removeEmailRelayById(ids)
                .launchIn(appScope)
        }
        navigate(intent)
    }

    val primaryActions = emailRelays
        .map { emailRelay ->
            val key = emailRelay.type
            FlatItemAction(
                id = key,
                leading = emailRelay.leadingLogoOrNull(),
                title = TextHolder.Value(emailRelay.name),
                onClick = onClick {
                    onNew(emailRelay)
                },
            )
        }
        .sortedWith(StringComparatorIgnoreCase { it.let { it.title as TextHolder.Value }.data })
        .toImmutableList()

    val itemsRawFlow = getEmailRelays()
    selectionHandle.removeMissingSelection(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
    ) { it.id }
    val selectionFlow = combine(
        itemsRawFlow,
        selectionHandle.idsFlow,
    ) { items, selectedItemIds ->
        val selectedItems = items
            .filter { it.id in selectedItemIds }
        items to selectedItems
    }
        .map { (allItems, selectedItems) ->
            if (selectedItems.isEmpty()) {
                return@map null
            }

            val actions = buildContextItems {
                section {
                    this += FlatItemAction(
                        id = "emailRelay.selection.delete",
                        leading = icon(Icons.Outlined.Delete),
                        title = Res.string.delete.wrap(),
                        danger = true,
                        onClick = onClick {
                            onDeleteByItems(selectedItems)
                        },
                    )
                }
            }
            Selection(
                count = selectedItems.size,
                actions = actions.toPersistentList(),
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
                        .map {
                            val relay = emailRelays
                                .firstOrNull { r -> r.type == it.type }
                            SelectionItem(
                                key = it.id.orEmpty(),
                                title = it.name,
                                text = relay?.name ?: it.type,
                                icon = VaultItemIcon.TextIcon.short(it.name),
                                accent = it.accentColor,
                            )
                        }
                        .toPersistentList()
                },
                onDeselect = selectionHandle::deselect,
            )
        }
    val itemsFlow = itemsRawFlow
        .mapLatestScoped { list ->
            val items = list
                .map {
                    val relay = emailRelays
                        .firstOrNull { r -> r.type == it.type }
                    val dropdown = buildContextItems {
                        section {
                            if (relay != null) {
                                this += FlatItemAction(
                                    id = "emailRelay.item.${it.id}.edit",
                                    icon = Icons.Outlined.Edit,
                                    title = Res.string.edit.wrap(),
                                    onClick = onClick {
                                        onEdit(
                                            model = relay,
                                            entity = it,
                                        )
                                    },
                                )
                            }
                            this += FlatItemAction(
                                id = "emailRelay.item.${it.id}.duplicate",
                                icon = Icons.Outlined.CopyAll,
                                title = Res.string.duplicate.wrap(),
                                onClick = onClick {
                                    onDuplicate(it)
                                },
                            )
                            this += FlatItemAction(
                                id = "emailRelay.item.${it.id}.delete",
                                icon = Icons.Outlined.Delete,
                                title = Res.string.delete.wrap(),
                                danger = true,
                                onClick = onClick {
                                    onDeleteByItems(listOf(it))
                                },
                            )
                        }
                    }
                    val icon = VaultItemIcon.TextIcon.short(it.name)

                    val selectableFlow = selectionHandle
                        .idsFlow
                        .map { selectedIds ->
                            SelectableItemStateRaw(
                                selecting = selectedIds.isNotEmpty(),
                                selected = it.id in selectedIds,
                            )
                        }
                        .distinctUntilChanged()
                        .map { raw ->
                            val onClick = if (raw.selecting) {
                                // lambda
                                selectionHandle::toggleSelection.partially1(it.id.orEmpty())
                            } else {
                                null
                            }
                            val onLongClick = if (raw.selecting) {
                                null
                            } else {
                                // lambda
                                selectionHandle::toggleSelection.partially1(it.id.orEmpty())
                            }
                            SelectableItemState(
                                selecting = raw.selecting,
                                selected = raw.selected,
                                onClick = onClick,
                                onLongClick = onLongClick,
                            )
                        }
                    val selectableStateFlow =
                        if (list.size >= 100) {
                            val sharing = SharingStarted.WhileSubscribed(1000L)
                            selectableFlow.persistingStateIn(this, sharing)
                        } else {
                            selectableFlow.stateIn(this)
                        }
                    EmailRelayListState.Item(
                        key = it.id.orEmpty(),
                        title = it.name,
                        service = relay?.name ?: it.type,
                        icon = icon,
                        accentLight = it.accentColor.light.toColor(),
                        accentDark = it.accentColor.dark.toColor(),
                        dropdown = dropdown,
                        selectableState = selectableStateFlow,
                    )
                }
                .toList()
            val itemsReShaped = items
                .mapListShape()
                .toImmutableList()
            itemsReShaped
        }
        .crashlyticsAttempt { e ->
            val msg = "Failed to get the email relay list!"
            EmailRelayListUiException(
                msg = msg,
                cause = e,
            )
        }
    val contentFlow = combine(
        selectionFlow,
        itemsFlow,
    ) { selection, itemsResult ->
        val contentOrException = itemsResult
            .map { items ->
                EmailRelayListState.Content(
                    revision = 0,
                    items = items,
                    selection = selection,
                    primaryActions = primaryActions,
                )
            }
        Loadable.Ok(contentOrException)
    }
    return contentFlow
        .map { content ->
            val state = EmailRelayListState(
                content = content,
            )
            Loadable.Ok(state)
        }
}

private fun EmailRelay.leadingLogoOrNull(): (@Composable () -> Unit)? {
    val resource = iconRes
        ?: return null
    return {
        Image(
            modifier = Modifier
                .fillMaxSize(),
            painter = painterResource(resource),
            contentDescription = null,
        )
    }
}
