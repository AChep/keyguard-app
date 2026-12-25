package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.collections
import com.artemchep.keyguard.res.native_collection_new_title
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeCollectionsScreen(accountId: String) {
    val loadableState = produceNativeCollectionsScreenState(
        accountId = accountId,
    )
    NativeCollectionsContent(
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeCollectionsContent(loadableState: Loadable<NativeCollectionsState>) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val state = loadableState.getOrNull()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = stringResource(Res.string.collections),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = rememberUpdatedState(
            newValue = state?.onCreate?.let { onCreate ->
                FabState(
                    onClick = onCreate,
                    model = null,
                )
            },
        ),
        floatingActionButton = {
            DefaultFab(
                icon = {
                    IconBox(main = Icons.Outlined.Add)
                },
                text = {
                    Text(
                        text = stringResource(Res.string.native_collection_new_title),
                    )
                },
            )
        },
    ) {
        if (state == null) {
            items(2) { SkeletonItem() }
        } else {
            nativeCollectionsBody(state)
        }
    }
}

private fun LazyListScope.nativeCollectionsBody(state: NativeCollectionsState) {
    state.groups.forEach { group ->
        item("group.${group.id}") {
            Section(text = group.title)
        }
        itemGroup(group.rows, key = { it.id }) { row ->
            NativeCollectionItem(
                collection = row,
            )
        }
    }
    state.emptyText?.let { text ->
        item("empty") {
            FlatItemSimpleExpressive(
                elevation = 1.dp,
                title = { Text(text) },
                enabled = true,
            )
        }
    }
}
