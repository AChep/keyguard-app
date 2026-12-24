package com.artemchep.keyguard.feature.localizationcontributors.directory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.service.localizationcontributors.LocalizationContributor
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.search.list.SearchListScaffold
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.UserIcon
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import org.jetbrains.compose.resources.stringResource

@Composable
fun LocalizationContributorsListScreen(
) {
    val loadableState = produceLocalizationContributorsListState()
    LocalizationContributorsListScreen(
        loadableState = loadableState,
    )
}

@Composable
fun LocalizationContributorsListScreen(
    loadableState: Loadable<LocalizationContributorsListState>,
) {
    SearchListScaffold(
        loadableState = loadableState,
        title = stringResource(Res.string.localization_contributors_title),
        searchPlaceholder = stringResource(Res.string.localization_contributors_search_placeholder),
        itemKey = { it.key },
        skeleton = {
            skeletonItems(
                avatar = SkeletonItemAvatar.LARGE,
                count = 20,
            )
        },
        noItems = {
            NoItemsPlaceholder()
        },
    ) { item ->
        LocalizationContributorItem(
            modifier = Modifier.animateItem(),
            item = item,
        )
    }
}

@Composable
private fun NoItemsPlaceholder() {
    EmptySearchView(
        text = {
            Text(
                text = stringResource(Res.string.localization_contributors_empty_label),
            )
        },
    )
}

@Composable
private fun LocalizationContributorItem(
    modifier: Modifier,
    item: LocalizationContributorsListState.Item,
) {
    FlatItemSimpleExpressive(
        modifier = modifier,
        shapeState = item.shapeState,
        leading = {
            BadgedBox(
                badge = {
                    if (item.index <= 2) {
                        LocalizationContributorCrown(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape),
                            index = item.index,
                        )
                    }
                },
            ) {
                ContributorAvatar(item.data.user)
            }
        },
        title = {
            Text(item.name)
        },
        text = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item.data.languages.forEach { language ->
                    Text(
                        text = language.name,
                    )
                }
            }
        },
        trailing = {
            Text(
                modifier = Modifier
                    .align(Alignment.CenterVertically),
                text = item.score.toString(),
                style = MaterialTheme.typography.titleSmall,
            )
            Spacer(
                modifier = Modifier
                    .width(8.dp),
            )
            ChevronIcon(
                modifier = Modifier
                    .align(Alignment.CenterVertically),
            )
        },
        onClick = item.onClick,
    )
}

@Composable
fun LocalizationContributorCrown(
    modifier: Modifier = Modifier,
    index: Int,
) {
    val backgroundColor = when (index) {
        0 -> Color(0xFFEFBF04)
        1 -> Color(0xFFC4C4C4)
        else -> Color(0xFFCE8946)
    }
    val contentColor = Color(0xFF000000)
    Icon(
        modifier = modifier
            .background(backgroundColor)
            .padding(2.dp),
        imageVector = Icons.Outlined.Star,
        contentDescription = null,
        tint = contentColor,
    )
}

@Composable
private fun ContributorAvatar(user: LocalizationContributor.User) {
    Avatar {
        UserIcon(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .clip(CircleShape),
            pictureUrl = user.avatarUrl,
        )
    }
}
