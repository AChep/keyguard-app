package com.artemchep.keyguard.feature.servicedirectory

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.favicon.FaviconUrl
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.search.list.SearchListScaffold
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.skeletonItems

private const val SKELETON_ITEMS_COUNT = 20

/**
 * @param url the website of the directory.
 */
@Composable
internal fun <Model> ServiceDirectoryListScaffold(
    loadableState: Loadable<ServiceDirectoryListState<Model>>,
    title: String,
    url: String,
    searchPlaceholder: String,
    errorText: String,
    noItems: @Composable () -> Unit,
    contentItem: @Composable (Modifier, ServiceDirectoryItem.Content<Model>) -> Unit,
) {
    SearchListScaffold(
        loadableState = loadableState,
        title = title,
        searchPlaceholder = searchPlaceholder,
        errorText = errorText,
        itemKey = { it.key },
        itemContentType = { it.contentType() },
        toolbarActions = {
            ServiceDirectoryBrowserButton(url = url)
        },
        skeleton = {
            serviceDirectorySkeleton()
        },
        noItems = {
            noItems()
        },
    ) { item ->
        when (item) {
            is ServiceDirectoryItem.Section -> Section(text = item.name)
            is ServiceDirectoryItem.Content -> contentItem(Modifier.animateItem(), item)
        }
    }
}

private fun ServiceDirectoryItem<*>.contentType(): String = when (this) {
    is ServiceDirectoryItem.Section -> "section"
    is ServiceDirectoryItem.Content -> "content"
}

@Composable
internal fun ServiceDirectoryBrowserButton(
    url: String,
) {
    val updatedNavigationController by rememberUpdatedState(LocalNavigationController.current)
    IconButton(
        onClick = {
            val intent = NavigationIntent.NavigateToBrowser(url)
            updatedNavigationController.queue(intent)
        },
    ) {
        IconBox(Icons.Outlined.OpenInBrowser)
    }
}

internal fun LazyListScope.serviceDirectorySkeleton() {
    item("skeleton.section") {
        SkeletonSection()
    }
    skeletonItems(
        avatar = SkeletonItemAvatar.SMALL,
        textWidthFraction = null,
        count = SKELETON_ITEMS_COUNT,
    )
}

@Composable
internal fun ServiceDirectoryFaviconIcon(
    favicon: FaviconUrl?,
) {
    FaviconIcon(
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape),
        imageModel = { favicon },
    )
}
