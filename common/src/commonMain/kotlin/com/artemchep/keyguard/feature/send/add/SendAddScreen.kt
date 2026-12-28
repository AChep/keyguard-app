package com.artemchep.keyguard.feature.send.add

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.ui.EditorItemContent
import com.artemchep.keyguard.feature.editor.ui.EditorOwnershipToolbar
import com.artemchep.keyguard.feature.editor.ui.EditorReviewMarker
import com.artemchep.keyguard.feature.editor.ui.EditorSaveFab
import com.artemchep.keyguard.feature.editor.ui.EditorScreenScope
import com.artemchep.keyguard.feature.editor.ui.OwnershipRowSkeleton
import com.artemchep.keyguard.feature.editor.ui.asContextItems
import com.artemchep.keyguard.feature.editor.ui.editorItemShapeState
import com.artemchep.keyguard.feature.editor.ui.editorNotice
import com.artemchep.keyguard.feature.editor.ui.editorSkeletonItems
import com.artemchep.keyguard.feature.editor.ui.rememberEditorListState
import com.artemchep.keyguard.feature.editor.ui.rememberSaveFabState
import com.artemchep.keyguard.feature.editor.ui.validationFocus
import com.artemchep.keyguard.feature.filepicker.FilePickerEffect
import com.artemchep.keyguard.feature.home.vault.component.SectionDivider
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior

@Composable
fun SendAddScreen(
    args: SendAddRoute.Args,
) {
    val loadableState = produceSendAddScreenState(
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
    SendAddScreen(
        addScreenScope = addScreenScope,
        loadableState = loadableState,
    )
}

@Composable
fun SendAddScreen(
    addScreenScope: EditorScreenScope,
    loadableState: Loadable<SendAddState>,
) {
    val listState = addScreenScope.rememberEditorListState(loadableState.getOrNull()?.editor)
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        listState = listState,
        modifier = Modifier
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
                    val actions = loadableState.getOrNull()?.actions.orEmpty().asContextItems()
                    OptionsButton(
                        actions = actions,
                    )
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
        )
    }
}

private fun LazyListScope.populateItems(
    addScreenScope: EditorScreenScope,
    loadableState: Loadable<SendAddState>,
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
        )
    },
)

private fun LazyListScope.populateItemsSkeleton(
    addScreenScope: EditorScreenScope,
) {
    item("ownership") {
        SendAddScreenToolbarSkeletonItem()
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
    state: SendAddState,
) {
    editorNotice(state.editor)
    item("ownership") {
        SendAddScreenToolbarItem(
            state = state,
        )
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
    val items = state.items
    itemsIndexed(
        items = items,
        key = { index, item -> item.id },
    ) { index, item ->
        with(addScreenScope) {
            EditorReviewMarker(state.editor, item.id)
            val shapeState = editorItemShapeState(
                list = items,
                index = index,
            )
            val modifier = Modifier.animateItem().then(validationFocus(item.id))
            val error = when (item) {
                is EditorItem.Enum, is EditorItem.Attachment -> state.editor.validation.error(item.id)
                else -> null
            }
            if (error == null) {
                EditorItemContent(modifier = modifier, item = item, shapeState = shapeState)
            } else {
                Column(modifier) {
                    EditorItemContent(item = item, shapeState = shapeState)
                    Text(
                        text = error,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun SendAddScreenToolbarItem(
    modifier: Modifier = Modifier,
    state: SendAddState,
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
private fun SendAddScreenToolbarSkeletonItem(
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
        OwnershipRowSkeleton(
            modifier = Modifier
                .padding(end = 8.dp),
            fraction = 0.5f,
        )
    }
}
