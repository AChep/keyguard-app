package com.artemchep.keyguard.feature.authrequest

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.platform.lifecycle.LeLifecycleState
import com.artemchep.keyguard.platform.lifecycle.LocalLifecycleStateFlow
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.auth_request_title
import com.artemchep.keyguard.res.auth_requests_refresh
import com.artemchep.keyguard.ui.DefaultProgressBar
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.button.TooltipIconButton
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource

@Composable
fun AuthRequestScreen(
    accountId: AccountId,
    requestId: String,
) {
    val state = produceAuthRequestScreenState(
        accountId = accountId,
        requestId = requestId,
    )
    AuthRequestContent(
        title = stringResource(Res.string.auth_request_title),
        emptyText = null,
        state = state,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AuthRequestContent(
    title: String,
    emptyText: String?,
    state: AuthRequestState,
) {
    ReloadOnResumeEffect(state)

    val scrollBehavior = ToolbarBehavior.behavior()
    val pullRefreshState = rememberPullRefreshState(
        refreshing = state.reloading,
        onRefresh = {
            state.onReload?.invoke()
        },
    )
    ScaffoldLazyColumn(
        modifier = Modifier
            .pullRefresh(pullRefreshState)
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(title)
                },
                navigationIcon = {
                    NavigationIcon()
                },
                actions = {
                    state.onReload?.let { reload ->
                        TooltipIconButton(
                            icon = Icons.Outlined.Refresh,
                            label = stringResource(Res.string.auth_requests_refresh),
                            onClick = reload,
                            enabled = !state.reloading,
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        pullRefreshState = pullRefreshState,
        overlay = {
            DefaultProgressBar(
                visible = state.reloading,
            )
        },
    ) {
        authRequestItems(
            items = state.items,
            emptyText = emptyText,
        )
    }
}

private fun LazyListScope.authRequestItems(
    items: Loadable<ImmutableList<AuthRequestItem>>,
    emptyText: String?,
) = when (items) {
    is Loadable.Loading -> {
        skeletonItems(
            avatar = SkeletonItemAvatar.SMALL,
        )
    }

    is Loadable.Ok -> {
        if (items.value.isEmpty() && emptyText != null) {
            item("empty") {
                EmptyView(
                    icon = {
                        Icon(Icons.Outlined.PhonelinkLock, null)
                    },
                    text = {
                        Text(emptyText)
                    },
                )
            }
        }

        items(
            items = items.value,
            key = { it.id },
        ) {
            AuthRequestItemContent(
                modifier = Modifier
                    .animateItem(),
                item = it,
            )
        }
    }
}

/**
 * Loads the requests again when the user comes back to the app:
 * the notifications hub is off while the app is in the background.
 */
@Composable
private fun ReloadOnResumeEffect(
    state: AuthRequestState,
) {
    val lifecycleFlow = LocalLifecycleStateFlow
    val onReload by rememberUpdatedState(state.onReload)
    LaunchedEffect(lifecycleFlow) {
        lifecycleFlow
            .map { lifecycleState -> lifecycleState >= LeLifecycleState.RESUMED }
            .distinctUntilChanged()
            // The screen loads the requests by itself when it opens.
            .drop(1)
            .filter { resumed -> resumed }
            .collect {
                onReload?.invoke()
            }
    }
}
