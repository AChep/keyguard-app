package com.artemchep.keyguard.feature.generator.wordlist.view

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeVisualStack
import com.artemchep.keyguard.feature.search.list.SearchListScaffold
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.DefaultFab
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import org.jetbrains.compose.resources.stringResource

@Composable
fun WordlistViewScreen(
    args: WordlistViewRoute.Args,
) {
    val loadableState = produceWordlistViewState(args)
    WordlistViewScreen(
        loadableState = loadableState,
    )
}

@Composable
fun WordlistViewScreen(
    loadableState: Loadable<WordlistViewState>,
) {
    val state = loadableState.getOrNull()
    val wordlist = state?.wordlist?.collectAsState()?.value

    // TODO: I should somehow sync it with the toolbar instead
    //  of assuming the placement of the composable.
    val visualStack = LocalNavigationNodeVisualStack.current
    val backVisible = visualStack.size > 1
    val searchIcon = !backVisible // otherwise it's too much icons in my opinion

    SearchListScaffold(
        loadableState = loadableState,
        title = wordlist?.wordlist?.name,
        searchPlaceholder = stringResource(Res.string.wordlist_word_search_placeholder),
        errorText = "Failed to load wordlist!",
        itemKey = { it.key },
        toolbarActions = {
            OptionsButton(actions = wordlist?.actions.orEmpty())
        },
        searchIcon = searchIcon,
        floatingActionState = rememberUpdatedState(
            newValue = FabState(
                onClick = wordlist?.onAddWords,
                model = null,
            ),
        ),
        floatingActionButton = {
            DefaultFab(
                icon = {
                    IconBox(main = Icons.Outlined.Add)
                },
                text = {
                    Text(
                        text = stringResource(Res.string.add),
                    )
                },
            )
        },
        skeleton = {
            skeletonItems()
        },
        noItems = { searching ->
            NoItemsPlaceholder(
                searching = searching,
            )
        },
    ) { item ->
        val wordActions = state?.wordActions
        val dropdown = remember(item.word, wordActions) {
            wordActions?.invoke(item.word).orEmpty()
        }
        AppItem(
            modifier = Modifier.animateItem(),
            item = item,
            dropdown = dropdown,
        )
    }
}

@Composable
private fun NoItemsPlaceholder(
    searching: Boolean,
) {
    if (searching) {
        EmptySearchView()
    } else {
        EmptyView(
            text = {
                Text(
                    text = stringResource(Res.string.wordlist_words_empty_label),
                )
            },
        )
    }
}

@Composable
private fun AppItem(
    modifier: Modifier,
    item: WordlistViewState.Item,
    dropdown: List<ContextItem>,
) {
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        content = {
            FlatItemTextContent(
                title = {
                    Text(item.name)
                },
            )
        },
        dropdown = dropdown,
    )
}
