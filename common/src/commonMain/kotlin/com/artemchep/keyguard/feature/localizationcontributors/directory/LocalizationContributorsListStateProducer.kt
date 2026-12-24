package com.artemchep.keyguard.feature.localizationcontributors.directory

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import arrow.core.partially1
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributor
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributorsService
import com.artemchep.keyguard.common.util.UniqueKeyBuilder
import com.artemchep.keyguard.feature.crashlytics.crashlyticsAttempt
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.search.keyboard.searchQueryShortcuts
import com.artemchep.keyguard.feature.search.search.indexed
import com.artemchep.keyguard.feature.search.search.mapSearch
import com.artemchep.keyguard.feature.search.search.mapShape
import com.artemchep.keyguard.feature.search.search.searchFilter
import com.artemchep.keyguard.feature.search.search.searchQueryHandle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

private class LocalizationContributorListUiException(
    msg: String,
    cause: Throwable,
) : RuntimeException(msg, cause)

@Composable
fun produceLocalizationContributorsListState(
) = with(currentKoinScope()) {
    produceLocalizationContributorsListState(
        localizationContributorsService = get(),
    )
}

@Composable
fun produceLocalizationContributorsListState(
    localizationContributorsService: LocalizationContributorsService,
): Loadable<LocalizationContributorsListState> = produceScreenState(
    key = "localization_contributors_list",
    initial = Loadable.Loading,
    args = arrayOf(),
) {
    localizationContributorsListStateProducer(
        localizationContributorsService = localizationContributorsService,
    )
}

suspend fun RememberStateFlowScope.localizationContributorsListStateProducer(
    localizationContributorsService: LocalizationContributorsService,
): Flow<Loadable<LocalizationContributorsListState>> {
    val queryHandle = searchQueryHandle("query")
    searchQueryShortcuts(queryHandle)
    val queryFlow = searchFilter(queryHandle)

    fun onClick(model: LocalizationContributor) {
        val url = "https://crowdin.com/profile/${model.user.username}"
        val intent = NavigationIntent.NavigateToBrowser(url)
        navigate(intent)
    }

    fun List<LocalizationContributor>.toItems(): List<LocalizationContributorsListState.Item> {
        val keyBuilder = UniqueKeyBuilder()
        return this
            .mapIndexed { index, contributor ->
                val score = contributor.translated
                LocalizationContributorsListState.Item(
                    key = keyBuilder.build(contributor.user.username),
                    name = AnnotatedString(contributor.user.fullName),
                    score = score,
                    index = index,
                    data = contributor,
                    onClick = ::onClick
                        .partially1(contributor),
                )
            }
    }

    val itemsFlow = localizationContributorsService.get()
        .asFlow()
        .map { apps ->
            apps
                .toItems()
                .indexed { it.name.text }
        }
        .mapSearch(
            handle = queryHandle,
        ) { item, result ->
            // Replace the origin text with the one with
            // search decor applied to it.
            item.copy(name = result.highlightedText)
        }
        .mapShape()
    val contentFlow = itemsFlow
        .crashlyticsAttempt { e ->
            val msg = "Failed to get the contributors list!"
            LocalizationContributorListUiException(
                msg = msg,
                cause = e,
            )
        }
    return contentFlow
        .map { content ->
            val state = LocalizationContributorsListState(
                filter = queryFlow,
                content = content,
            )
            Loadable.Ok(state)
        }
}
