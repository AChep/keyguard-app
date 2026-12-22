package com.artemchep.keyguard.feature.privilegedapp

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.launchIn
import com.artemchep.keyguard.common.model.DPrivilegedApp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.GetPrivilegedApps
import com.artemchep.keyguard.common.usecase.RemovePrivilegedAppById
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.selection.SelectionContent
import com.artemchep.keyguard.ui.selection.SelectionItem
import com.artemchep.keyguard.ui.selection.selectableState
import com.artemchep.keyguard.ui.selection.selectionFlow
import com.artemchep.keyguard.ui.selection.selectionHandle
import kotlin.collections.map
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.koin.compose.currentKoinScope

private class PrivilegedAppListUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun producePrivilegedAppListState(
) = with(currentKoinScope()) {
    producePrivilegedAppListState(
        confirmationRouteFactory = get(),
        removePrivilegedAppById = get(),
        getPrivilegedApps = get(),
    )
}

@Composable
fun producePrivilegedAppListState(
    confirmationRouteFactory: ConfirmationRouteFactory,
    removePrivilegedAppById: RemovePrivilegedAppById,
    getPrivilegedApps: GetPrivilegedApps,
): Loadable<PrivilegedAppListState> = produceScreenState(
    key = "privilegedapp_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    val selectionHandle = selectionHandle("selection")

    // Translations
    val sectionUserAppsText = translate(Res.string.privilegedapps_user_apps)
    val sectionCommunityAppsText = translate(Res.string.privilegedapps_community_apps)

    suspend fun onDeleteByItems(
        items: List<DPrivilegedApp>,
    ) {
        val title = if (items.size > 1) {
            translate(Res.string.privilegedapps_delete_many_confirmation_title)
        } else {
            translate(Res.string.privilegedapps_delete_one_confirmation_title)
        }
        val message = items
            .joinToString(separator = "\n") { it.name.orEmpty() }
        val intent = createConfirmationDialogIntent(
            confirmationRouteFactory = confirmationRouteFactory,
            icon = icon(Icons.Outlined.Delete),
            title = title,
            message = message,
        ) {
            val ids = items
                .mapNotNull { it.id }
                .toSet()
            removePrivilegedAppById(ids)
                .launchIn(appScope)
        }
        navigate(intent)
    }

    fun DPrivilegedApp.toItem(): PrivilegedAppListState.Item.Content {
        val app = this
        val canEdit = app.source == DPrivilegedApp.Source.USER
        val dropdown = buildContextItems {
            section {
                if (canEdit) this += FlatItemAction(
                    id = "privilegedApp.${app.id}.delete",
                    icon = Icons.Outlined.Delete,
                    title = Res.string.delete.wrap(),
                    danger = true,
                    onClick = onClick {
                        onDeleteByItems(
                            items = listOf(app),
                        )
                    },
                )
            }
        }

        return PrivilegedAppListState.Item.Content(
            key = app.id.orEmpty(),
            title = app.packageName,
            cert = app.certFingerprintSha256,
            dropdown = dropdown,
            selectableState = selectionHandle.selectableState(app.id),
        )
    }

    fun List<DPrivilegedApp>.toItems(): List<PrivilegedAppListState.Item.Content> = this
        .map { app ->
            app.toItem()
        }

    val itemsRawFlow = getPrivilegedApps()
    val selectionFlow = selectionHandle.selectionFlow(
        scope = screenScope,
        itemsFlow = itemsRawFlow,
        getId = { it.id },
    ) { selectedItems ->
        val canEdit = selectedItems
            .all { it.source == DPrivilegedApp.Source.USER }

        val actions = buildContextItems {
            section {
                if (canEdit) this += FlatItemAction(
                    id = "privilegedApp.selection.delete",
                    leading = icon(Icons.Outlined.Delete),
                    title = Res.string.delete.wrap(),
                    danger = true,
                    onClick = onClick {
                        onDeleteByItems(
                            items = selectedItems,
                        )
                    },
                )
            }
        }
        SelectionContent(
            actions = actions,
            items = {
                selectedItems
                    .map {
                        SelectionItem(
                            key = it.id.orEmpty(),
                            title = it.packageName,
                            text = it.certFingerprintSha256,
                        )
                    }
                    .toPersistentList()
            },
        )
    }
    val itemsFlow = itemsRawFlow
        .map { list ->
            val userItems = list
                .filter { it.source == DPrivilegedApp.Source.USER }
                .toItems()
                .mapListShape()
            val communityItems = list
                .filter { it.source == DPrivilegedApp.Source.APP }
                .toItems()
                .mapListShape()
            sequence {
                if (userItems.isNotEmpty()) {
                    val sectionItem = PrivilegedAppListState.Item.Section(
                        key = "section.user",
                        name = sectionUserAppsText,
                    )
                    yield(sectionItem)
                }
                yieldAll(userItems)

                if (communityItems.isNotEmpty()) {
                    val sectionItem = PrivilegedAppListState.Item.Section(
                        key = "section.community",
                        name = sectionCommunityAppsText,
                    )
                    yield(sectionItem)
                }
                yieldAll(communityItems)
            }.toPersistentList()
        }
        .crashlyticsAttempt { e ->
            val msg = "Failed to get the privileged app list!"
            PrivilegedAppListUiException(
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
                PrivilegedAppListState.Content(
                    revision = 0,
                    items = items,
                    selection = selection,
                    primaryAction = null,
                )
            }
        Loadable.Ok(contentOrException)
    }
    contentFlow
        .map { content ->
            val state = PrivilegedAppListState(
                content = content,
            )
            Loadable.Ok(state)
        }
}
