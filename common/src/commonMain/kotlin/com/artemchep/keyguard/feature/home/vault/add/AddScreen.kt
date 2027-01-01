@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.feature.home.vault.add

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.common.LocalMaskOnFocusLoss
import com.artemchep.keyguard.feature.editor.ui.EditorItemContent
import com.artemchep.keyguard.feature.editor.ui.EditorOwnershipToolbar
import com.artemchep.keyguard.feature.editor.ui.EditorReviewMarker
import com.artemchep.keyguard.feature.editor.ui.EditorSaveFab
import com.artemchep.keyguard.feature.editor.ui.EditorScreenScope
import com.artemchep.keyguard.feature.editor.ui.OWNERSHIP_ACCOUNT_WEIGHT
import com.artemchep.keyguard.feature.editor.ui.OwnershipRowSkeleton
import com.artemchep.keyguard.feature.editor.ui.asFlatAction
import com.artemchep.keyguard.feature.editor.ui.editorItemShapeState
import com.artemchep.keyguard.feature.editor.ui.editorNotice
import com.artemchep.keyguard.feature.editor.ui.editorSkeletonItems
import com.artemchep.keyguard.feature.editor.ui.rememberEditorListState
import com.artemchep.keyguard.feature.editor.ui.rememberSaveFabState
import com.artemchep.keyguard.feature.editor.ui.validationFocus
import com.artemchep.keyguard.feature.entryicon.EntryImageView
import com.artemchep.keyguard.feature.filepicker.FileDropPlaceholder
import com.artemchep.keyguard.feature.filepicker.FilePickerEffect
import com.artemchep.keyguard.feature.filepicker.filesDropTarget
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.SectionDivider
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.button.FavouriteToggleButton
import com.artemchep.keyguard.ui.icons.DropdownIcon
import com.artemchep.keyguard.ui.icons.Stub
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.icons.presentation
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import kotlinx.collections.immutable.toImmutableList
import org.jetbrains.compose.resources.stringResource

@Composable
fun AddScreen(
    args: AddRoute.Args,
) {
    val loadableState = produceAddScreenState(
        args = args,
    )

    val state = loadableState.getOrNull()
    if (state != null) {
        FilePickerEffect(
            flow = state.sideEffects.filePickerIntentFlow,
        )
    }

    val addScreenScope = remember {
        val addScreenBehavior = args.behavior
        EditorScreenScope(
            initialFocusRequested = !addScreenBehavior.autoShowKeyboard,
        )
    }
    // Provide all the items to the shared
    // scope for every item to access.
    run {
        val items = loadableState.getOrNull()?.items.orEmpty()
        addScreenScope.updateItems(items)
    }
    CompositionLocalProvider(LocalMaskOnFocusLoss provides (args.received != null)) {
        AddScreenContent(
            addScreenScope = addScreenScope,
            loadableState = loadableState,
        )
    }
}

@Composable
internal fun EntryOptionsButton(
    actions: List<FlatItemAction>,
    iconPicker: AddState.IconPicker,
) {
    OptionsButton(contentDescription = stringResource(Res.string.more_actions)) {
        actions.forEach { DropdownMenuItemFlat(action = it) }
        val current = iconPicker.selected.presentation()
        DropdownMenuItemFlat(
            action = FlatItemAction(
                title = TextHolder.Res(Res.string.entry_icon_choose),
                text = if (iconPicker.image?.png == null) TextHolder.Res(current.label) else null,
                leading = iconPicker.image?.png?.let { png ->
                    { EntryImageView(png, Modifier.size(24.dp).clip(CircleShape)) }
                } ?: icon(current.vector()),
                onClick = iconPicker.onOpen,
            ),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddScreenContent(
    addScreenScope: EditorScreenScope,
    loadableState: Loadable<AddState>,
) {
    val listState = addScreenScope.rememberEditorListState(loadableState.getOrNull()?.editor)
    val scrollBehavior = ToolbarBehavior.behavior()
    val fileDrag = loadableState.getOrNull()?.fileDrag
    var fileDragActive by remember(fileDrag) {
        mutableStateOf(false)
    }
    ScaffoldLazyColumn(
        listState = listState,
        modifier = Modifier
            .filesDropTarget(
                onDragActiveChange = { isActive ->
                    fileDragActive = isActive
                },
                onFilesDrop = fileDrag?.onFilesDrop,
            )
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    val title = loadableState.getOrNull()?.title
                    if (title != null) {
                        Text(title)
                    } else {
                        SkeletonText(
                            modifier = Modifier
                                .fillMaxWidth(0.4f),
                        )
                    }
                },
                navigationIcon = {
                    NavigationIcon()
                },
                actions = {
                    val state = loadableState.getOrNull()
                    val fav = state?.favourite

                    val checked = fav?.checked == true
                    val onChange = fav?.onChange
                    FavouriteToggleButton(
                        modifier = Modifier
                            .then(
                                loadableState.fold(
                                    ifLoading = {
                                        Modifier
                                            .shimmer()
                                    },
                                    ifOk = {
                                        Modifier
                                    },
                                ),
                            ),
                        favorite = checked,
                        onChange = onChange,
                    )

                    state?.iconPicker?.let { picker ->
                        EntryOptionsButton(state.actions.map { it.asFlatAction() }, picker)
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = rememberSaveFabState(loadableState.getOrNull()?.onSave),
        floatingActionButton = { EditorSaveFab(loadableState.getOrNull()?.editor) },
        listVerticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        populateItems(
            addScreenScope = addScreenScope,
            loadableState = loadableState,
            fileDragActive = fileDragActive,
        )
    }
}

private fun LazyListScope.populateItems(
    addScreenScope: EditorScreenScope,
    loadableState: Loadable<AddState>,
    fileDragActive: Boolean,
) = loadableState.fold(
    ifLoading = {
        populateItemsSkeleton(
            addScreenScope = addScreenScope,
        )
    },
    ifOk = { state ->
        populateItemsContent(
            addScreenScope = addScreenScope,
            state = state,
            fileDragActive = fileDragActive,
        )
    },
)

private fun LazyListScope.populateItemsSkeleton(
    addScreenScope: EditorScreenScope,
) {
    item("ownership") {
        AddScreenToolbarSkeletonItem()
    }
    item("ownership.section") {
        SectionDivider()
    }
    item("items") {
        Spacer(
            modifier = Modifier
                .height(24.dp),
        )
    }
    with(addScreenScope) {
        editorSkeletonItems()
    }
}

private fun LazyListScope.populateItemsContent(
    addScreenScope: EditorScreenScope,
    state: AddState,
    fileDragActive: Boolean,
) {
    editorNotice(state.editor)
    if (state.editor.unavailable || state.editor.retry != null || state.editor.checking) return
    item("ownership") {
        AddScreenToolbarItem(
            state = state,
        )
    }
    item("ownership.section") {
        SectionDivider()
    }
    if (state.merge != null) {
        item("merge") {
            AddScreenMergeItem(
                modifier = Modifier,
                state = state.merge,
            )
        }
        item("merge.section") {
            SectionDivider()
        }
    }
    item("items") {
        Spacer(
            modifier = Modifier
                .height(24.dp),
        )
    }

    val items = state.items
    val fileDrag = state.fileDrag
    items.forEachIndexed { index, item ->
        if (
            fileDragActive &&
            fileDrag != null &&
            fileDrag.anchorItemId == item.id
        ) {
            item("${fileDrag.anchorItemId}.drop") {
                FileDropPlaceholder(
                    text = fileDrag.text,
                )
            }
        }
        item(item.id) {
            with(addScreenScope) {
                EditorReviewMarker(state.editor, item.id)
                val shapeState = editorItemShapeState(
                    list = items,
                    index = index,
                )
                EditorItemContent(
                    modifier = Modifier
                        .animateItem()
                        .then(validationFocus(item.id)),
                    item = item,
                    shapeState = shapeState,
                )
            }
        }
    }
}

@Composable
private fun AddScreenToolbarItem(
    modifier: Modifier = Modifier,
    state: AddState,
) {
    EditorOwnershipToolbar(
        modifier = modifier,
        account = state.ownership.ui.account,
        organization = state.ownership.ui.organization,
        collection = state.ownership.ui.collection,
        folder = state.ownership.ui.folder,
        onClick = state.ownership.ui.onClick,
    )
}

@Composable
private fun AddScreenToolbarSkeletonItem(
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = 8.dp,
                vertical = 2.dp,
            )
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OwnershipRowSkeleton(
                modifier = Modifier
                    .weight(OWNERSHIP_ACCOUNT_WEIGHT),
                fraction = 0.5f,
            )
            Spacer(modifier = Modifier.width(8.dp))
            OwnershipRowSkeleton(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                fraction = 0.75f,
            )
        }
        OwnershipRowSkeleton(
            modifier = Modifier
                .padding(end = 8.dp),
            fraction = 0.35f,
        )
    }
}

@Composable
private fun AddScreenMergeItem(
    modifier: Modifier = Modifier,
    state: AddState.Merge,
) = Column(
    modifier = modifier,
) {
    ExpandedIfNotEmpty(
        valueOrNull = state.note,
    ) { note ->
        FlatSimpleNote(
            modifier = Modifier,
            note = note,
        )
    }
    Spacer(
        modifier = Modifier
            .height(8.dp),
    )

    val updatedOnChangeState by rememberUpdatedState(state.onChangePostAction)
    val postActionIconImageVector = remember(state.postAction) {
        state.postAction.iconImageVector()
            .takeIf { it !== Icons.Stub }
    }
    val postActionTitleStringRes = remember(state.postAction) {
        state.postAction.mergeActionTitle()
    }
    val postActionDropdown = remember {
        mergePostActions
            .map { postAction ->
                val titleRes = postAction.mergeActionTitle()
                val icon = postAction.iconImageVector()
                FlatItemAction(
                    icon = icon,
                    title = TextHolder.Res(titleRes),
                    onClick = {
                        updatedOnChangeState?.invoke(postAction)
                    },
                )
            }
            .toImmutableList()
    }
    FlatDropdownSimpleExpressive(
        dropdown = postActionDropdown,
        leading = postActionIconImageVector
            ?.let { icon ->
                icon<RowScope>(icon)
            },
        title = {
            Text(
                text = stringResource(postActionTitleStringRes),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        trailing = {
            DropdownIcon()
        },
    )
}

private fun CreateRequest.Merge.PostAction?.iconImageVector() = when (this) {
    null -> Icons.Stub
    CreateRequest.Merge.PostAction.TRASH -> Icons.Outlined.Delete
    CreateRequest.Merge.PostAction.ARCHIVE -> Icons.Outlined.Archive
}
