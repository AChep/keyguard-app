package com.artemchep.keyguard.feature.agent.filter

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.search.filter.FilterItems
import com.artemchep.keyguard.feature.search.filter.component.VaultHomeScreenFilterPaneNumberOfItems
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.agent_filters_note_save_to_apply
import com.artemchep.keyguard.res.agent_filters_title
import com.artemchep.keyguard.res.save
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeyAgentFiltersScreen(
    protocol: StringResource,
    state: Loadable<KeyAgentFiltersState>,
) {
    val editor = state.getOrNull()
    val scrollBehavior = ToolbarBehavior.behavior()
    val fabState = editor?.let { FabState(onClick = it.onSave, model = null) }

    ScaffoldColumn(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.agent_filters_title, stringResource(protocol))) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
            )
        },
        floatingActionState = rememberUpdatedState(fabState),
        floatingActionButton = {
            if (editor != null) {
                FilterActions(onReset = editor.onReset)
            }
        },
    ) {
        if (editor == null) return@ScaffoldColumn
        Text(
            modifier = Modifier.padding(horizontal = Dimens.contentPadding, vertical = 8.dp),
            text = stringResource(Res.string.agent_filters_note_save_to_apply),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        VaultHomeScreenFilterPaneNumberOfItems(count = editor.count)
        FilterItems(items = editor.filters)
    }
}

@Composable
private fun FabScope.FilterActions(onReset: (() -> Unit)?) {
    val resetOnClick by rememberUpdatedState(onReset)
    val resetAlpha = if (onReset != null) 1f else DisabledEmphasisAlpha
    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SmallFloatingActionButton(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.combineAlpha(resetAlpha),
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer.combineAlpha(resetAlpha),
            onClick = { resetOnClick?.invoke() },
        ) {
            Icon(
                imageVector = Icons.Outlined.Clear,
                contentDescription = null,
            )
        }
        DefaultFab(
            icon = { IconBox(main = Icons.Outlined.Save) },
            text = { Text(stringResource(Res.string.save)) },
        )
    }
}
