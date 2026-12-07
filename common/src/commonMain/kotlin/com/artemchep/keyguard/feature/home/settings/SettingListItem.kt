package com.artemchep.keyguard.feature.home.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.artemchep.keyguard.common.model.Premium
import com.artemchep.keyguard.common.usecase.GetPurchased
import com.artemchep.keyguard.feature.home.settings.component.rememberAppUpdateOnClick
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.rememberFlatSurfaceExpressiveColor
import com.artemchep.keyguard.feature.home.vault.component.surfaceShape
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.onboarding.OnboardingItem
import com.artemchep.keyguard.feature.onboarding.onboardingItemsPremium
import com.artemchep.keyguard.platform.LocalAnimationFactor
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.update_available_title
import com.artemchep.keyguard.res.update_available_version_text
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.shape.LerpCornerShape
import com.artemchep.keyguard.ui.theme.LocalExpressive
import com.artemchep.keyguard.ui.theme.info
import com.artemchep.keyguard.ui.theme.selectedContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

/**
 * A settings category: a colored icon tile and a title. A selected row,
 * the one shown in the detail pane, morphs into a pill.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingListItem(
    item: SettingsItem,
    selected: Boolean,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    // Starts at its target, so a row that is selected
    // on first composition does not animate.
    val progress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
    )
    val fraction = progress.coerceIn(0f, 1f)
    val backgroundColor = lerp(
        start = rememberFlatSurfaceExpressiveColor(),
        stop = MaterialTheme.colorScheme.selectedContainer,
        fraction = fraction,
    )
    val contentColor = lerp(
        start = LocalContentColor.current,
        stop = contentColorFor(MaterialTheme.colorScheme.selectedContainer),
        fraction = fraction,
    )
    val shape = LerpCornerShape(
        start = surfaceShape(
            shapeState = item.shapeState,
            expressive = LocalExpressive.current,
        ),
        stop = CircleShape,
        fraction = progress,
    )
    FlatItemLayoutExpressive(
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        shapeState = item.shapeState,
        shape = shape,
        leading = {
            SettingsIconTile(
                icon = item.icon,
                color = item.iconColor.resolve(),
                shape = item.iconShape?.toShape(),
            )
        },
        trailing = if (showChevron) {
            // composable
            {
                ChevronIcon(
                    modifier = Modifier
                        .size(20.dp),
                )
            }
        } else {
            null
        },
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = textResource(item.title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                },
                text = item.subtitle,
            )
        },
        onClick = onClick,
    )
}

/**
 * The second line of the Premium row, shown only while Premium is locked.
 * It cycles through the premium features.
 */
@Composable
fun SettingListPremiumSubtitle() {
    val getPurchased = koinInject<GetPurchased>()
    val premium by remember(getPurchased) {
        getPurchased()
    }.collectAsState(null)
    // Nothing to sell once Premium is purchased or comes with the
    // build; nothing to show before the state is known.
    if (premium != Premium.NONE) {
        return
    }

    val features = onboardingItemsPremium
    if (features.isEmpty()) {
        return
    }
    PremiumFeatureTicker(
        features = features,
    )
}

@Composable
private fun PremiumFeatureTicker(
    features: List<OnboardingItem>,
) {
    val titles = features.map { stringResource(it.title) }
    // A screen reader reads all the features at once.
    val description = remember(titles) { titles.joinToString() }
    // With the animations off the line stays on the first feature.
    val motionEnabled = LocalAnimationFactor > 0f
    val index by remember(features.size, motionEnabled) {
        flow {
            var i = 0
            emit(i)
            while (motionEnabled) {
                delay(PREMIUM_FEATURE_TICKER_DELAY_MS)
                i = (i + 1) % features.size
                emit(i)
            }
        }
    }.collectAsStateWithLifecycle(0)
    val accent = SettingsTileColor.PURPLE.resolve()
    AnimatedContent(
        // A fixed width: only the slide animates, not the size.
        modifier = Modifier
            .fillMaxWidth()
            .clearAndSetSemantics {
                contentDescription = description
            },
        targetState = index,
        transitionSpec = {
            val enter = slideInVertically { it } + fadeIn()
            val exit = slideOutVertically { -it } + fadeOut()
            (enter togetherWith exit)
                .using(SizeTransform(clip = true))
        },
    ) { i ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = features[i].icon
            if (icon != null) {
                Icon(
                    modifier = Modifier
                        .size(16.dp),
                    imageVector = icon,
                    contentDescription = null,
                    tint = accent,
                )
                Spacer(
                    modifier = Modifier
                        .width(4.dp),
                )
            }
            Text(
                text = titles[i],
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val PREMIUM_FEATURE_TICKER_DELAY_MS = 2600L

/**
 * A newer release of the app. Opens the release page or the
 * store listing, if there is one, see [rememberAppUpdateOnClick].
 */
@Composable
fun SettingListUpdateItem(
    item: SettingsUpdateItem,
) {
    val onClick = rememberAppUpdateOnClick(item.update)
    FlatSimpleNote(
        modifier = Modifier
            .padding(bottom = 8.dp),
        type = SimpleNote.Type.INFO,
        title = stringResource(Res.string.update_available_title),
        text = stringResource(Res.string.update_available_version_text, item.update.version),
        leading = {
            Icon(
                imageVector = Icons.Outlined.NewReleases,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.info,
            )
        },
        trailing = if (onClick != null) {
            // composable
            {
                ChevronIcon()
            }
        } else {
            null
        },
        onClick = onClick,
    )
}
