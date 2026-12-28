package com.artemchep.keyguard.feature.justdeleteme.directory

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.artemchep.keyguard.URL_JUST_DELETE_ME
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.justdeleteme.JustDeleteMeServiceInfo
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.justdeleteme.AhDifficulty
import com.artemchep.keyguard.feature.navigation.navigationNextEntryOrNull
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryFaviconIcon
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryItem
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListScaffold
import com.artemchep.keyguard.feature.servicedirectory.ServiceDirectoryListState
import com.artemchep.keyguard.feature.twopane.LocalHasDetailPane
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.justdeleteme_empty_label
import com.artemchep.keyguard.res.justdeleteme_search_placeholder
import com.artemchep.keyguard.res.justdeleteme_title
import com.artemchep.keyguard.ui.theme.selectedContainer
import org.jetbrains.compose.resources.stringResource

@Composable
fun JustDeleteMeListScreen(
) {
    val loadableState = produceJustDeleteMeServiceListState()
    JustDeleteMeListScreen(
        loadableState = loadableState,
    )
}

@Composable
fun JustDeleteMeListScreen(
    loadableState: Loadable<ServiceDirectoryListState<JustDeleteMeServiceInfo>>,
) {
    ServiceDirectoryListScaffold(
        loadableState = loadableState,
        title = stringResource(Res.string.justdeleteme_title),
        url = URL_JUST_DELETE_ME,
        searchPlaceholder = stringResource(Res.string.justdeleteme_search_placeholder),
        errorText = "Failed to load app list!",
        noItems = {
            NoItemsPlaceholder()
        },
        contentItem = { modifier, item ->
            JustDeleteMeServiceItem(
                modifier = modifier,
                item = item,
            )
        },
    )
}

@Composable
private fun NoItemsPlaceholder() {
    EmptySearchView(
        text = {
            Text(
                text = stringResource(Res.string.justdeleteme_empty_label),
            )
        },
    )
}

@Composable
private fun JustDeleteMeServiceItem(
    modifier: Modifier,
    item: ServiceDirectoryItem.Content<JustDeleteMeServiceInfo>,
) {
    val backgroundColor = run {
        if (LocalHasDetailPane.current) {
            val nextEntry = navigationNextEntryOrNull()
            val nextRoute = nextEntry?.route as? JustDeleteMeServiceViewFullRoute

            val selected = nextRoute?.args?.justDeleteMe?.name == item.name.text
            if (selected) {
                return@run MaterialTheme.colorScheme.selectedContainer
            }
        }

        Color.Unspecified
    }
    FlatItemSimpleExpressive(
        modifier = modifier,
        backgroundColor = backgroundColor,
        shapeState = item.shapeState,
        leading = {
            ServiceDirectoryFaviconIcon(item.favicon)
        },
        title = {
            Text(item.name)
        },
        trailing = {
            AhDifficulty(
                modifier = Modifier,
                model = item.data,
            )
        },
        onClick = item.onClick,
    )
}
