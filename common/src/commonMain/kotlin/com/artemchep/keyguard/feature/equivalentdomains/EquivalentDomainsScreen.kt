@file:OptIn(ExperimentalMaterial3Api::class)

package com.artemchep.keyguard.feature.equivalentdomains

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.button.TooltipIconButton
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
fun EquivalentDomainsScreen(
    args: EquivalentDomainsRoute.Args,
) {
    val state = produceEquivalentDomainsScreenState(
        args = args,
    )
    EquivalentDomainsContent(
        state = state,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EquivalentDomainsContent(
    state: EquivalentDomainsState,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.equivalent_domains)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = scrollBehavior,
                actions = {
                    val controller = LocalNavigationController.current
                    TooltipIconButton(
                        icon = Icons.AutoMirrored.Outlined.HelpOutline,
                        label = stringResource(Res.string.learn_more),
                        onClick = {
                            controller.queue(
                                NavigationIntent.NavigateToBrowser(
                                    url = "https://bitwarden.com/help/uri-match-detection/#equivalent-domains",
                                ),
                            )
                        },
                    )
                },
            )
        },
    ) {
        when (val contentState = state.content) {
            is Loadable.Loading -> skeletonItems()

            is Loadable.Ok -> {
                val items = contentState.value.items
                if (items.isEmpty()) {
                    item("empty") {
                        EmptyView(
                            text = {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(stringResource(Res.string.equivalent_domains_empty_label))
                                    Text(
                                        stringResource(Res.string.equivalent_domains_empty_text),
                                        style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            },
                        )
                    }
                }

                items(
                    items = items,
                    key = { it.key },
                ) {
                    EquivalentDomainsItem(
                        modifier = Modifier
                            .animateItem(),
                        item = it,
                    )
                }
            }
        }
    }
}

@Composable
private fun EquivalentDomainsItem(
    modifier: Modifier = Modifier,
    item: EquivalentDomainsState.Content.Item,
) = when (item) {
    is EquivalentDomainsState.Content.Item.Section -> EquivalentDomainsSectionItem(modifier, item)
    is EquivalentDomainsState.Content.Item.Content -> EquivalentDomainsContentItem(modifier, item)
}

@Composable
private fun EquivalentDomainsSectionItem(
    modifier: Modifier = Modifier,
    item: EquivalentDomainsState.Content.Item.Section,
) {
    Section(
        modifier = modifier,
        text = item.text,
    )
}

@Composable
private fun EquivalentDomainsContentItem(
    modifier: Modifier = Modifier,
    item: EquivalentDomainsState.Content.Item.Content,
) {
    val labels = listOfNotNull(
        stringResource(Res.string.urlrule_global_label).takeIf { item.global },
        stringResource(Res.string.urlrule_excluded_label).takeIf { item.excluded },
    )
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        title = {
            Text(item.title)
        },
        text = if (labels.isEmpty()) {
            null
        } else {
            { Text(labels.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
        onClick = item.onClick.takeUnless { item.excluded },
        enabled = true,
    )
}
