package com.artemchep.keyguard.feature.home.settings.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.Product
import com.artemchep.keyguard.common.model.Subscription
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.usecase.GetProducts
import com.artemchep.keyguard.common.usecase.GetSubscriptions
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.surfaceColorAtElevationSemi
import com.artemchep.keyguard.feature.onboarding.OnboardingCard
import com.artemchep.keyguard.feature.onboarding.onboardingItemsPremium
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LocalLeContext
import com.artemchep.keyguard.platform.util.hasWebPurchase
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.DefaultEmphasisAlpha
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.FlatTextFieldBadge
import com.artemchep.keyguard.ui.GridLayout
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.icons.KeyguardPremium
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.infoContainer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import org.jetbrains.compose.resources.stringResource
import org.koin.core.scope.Scope

private const val SubscriptionsCountDefault = 2
private const val ProductsCountDefault = 1

fun settingSubscriptionsProvider(
    koinScope: Scope,
): SettingComponent = if (CurrentPlatform.hasWebPurchase(koinScope.get())) {
    settingSubscriptionsWebProvider(
        getPurchased = koinScope.get(),
    )
} else {
    settingSubscriptionsProvider(
        getSubscriptions = koinScope.get(),
        getProducts = koinScope.get(),
    )
}

fun settingSubscriptionsProvider(
    getSubscriptions: GetSubscriptions,
    getProducts: GetProducts,
): SettingComponent = combine(
    getSubscriptions()
        .loadable(),
    getProducts()
        .loadable(),
) { loadableSubscriptions, loadableProducts ->
    SettingIi(
        search = SettingIi.Search(
            group = "subscription",
            tokens = listOf(
                "subscription",
                "premium",
            ),
        ),
    ) {
        SettingSubscriptions(
            loadableSubscriptions = loadableSubscriptions,
            loadableProducts = loadableProducts,
        )
    }
}

fun <T> Flow<T>.loadable(): Flow<Loadable<T>> = this
    .map {
        val state: Loadable<T> = Loadable.Ok(it)
        state
    }
    .onStart {
        val initialState = Loadable.Loading
        emit(initialState)
    }

@Composable
private fun SettingSubscriptions(
    loadableSubscriptions: Loadable<List<Subscription>?>,
    loadableProducts: Loadable<List<Product>?>,
) {
    LocalSettingPaneComponents.current.KgBlock {
        SettingSubscriptionsHeader()
        Section(text = stringResource(Res.string.pref_item_premium_membership_section_subscriptions_title))
        loadableSubscriptions.fold(
            ifLoading = {
                SettingGroupLayout {
                    repeat(SubscriptionsCountDefault) {
                        SettingSubscriptionSkeletonItem(
                            modifier = Modifier,
                        )
                    }
                }
            },
            ifOk = { subscriptions ->
                if (subscriptions == null) {
                    FlatSimpleNote(
                        text = stringResource(Res.string.pref_item_premium_membership_failed_to_load_subscriptions),
                        type = SimpleNote.Type.WARNING,
                    )
                    return@fold
                }
                SettingGroupLayout {
                    subscriptions.forEach { subscription ->
                        SettingSubscriptionItem(
                            modifier = Modifier,
                            subscription = subscription,
                        )
                    }
                }
            },
        )
        Text(
            stringResource(Res.string.pref_item_premium_membership_section_subscriptions_note),
            modifier = Modifier
                .padding(top = 16.dp)
                .padding(horizontal = Dimens.textHorizontalPadding),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalContentColor.current
                .combineAlpha(MediumEmphasisAlpha),
            fontSize = 12.sp,
        )
        Section(text = stringResource(Res.string.pref_item_premium_membership_section_products_title))
        loadableProducts.fold(
            ifLoading = {
                SettingGroupLayout {
                    repeat(ProductsCountDefault) {
                        SettingSubscriptionSkeletonItem()
                    }
                }
            },
            ifOk = { products ->
                if (products == null) {
                    FlatSimpleNote(
                        text = stringResource(Res.string.pref_item_premium_membership_failed_to_load_products),
                        type = SimpleNote.Type.WARNING,
                    )
                    return@fold
                }
                SettingGroupLayout {
                    products.forEach { product ->
                        SettingProductItem(
                            product = product,
                        )
                    }
                }
            },
        )
    }
}

@Composable
internal fun ColumnScope.SettingSubscriptionsHeader() {
    Text(
        stringResource(Res.string.pref_item_premium_membership_title),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding),
    )
    Text(
        stringResource(Res.string.pref_item_premium_membership_text),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier
            .padding(top = 4.dp)
            .padding(horizontal = Dimens.textHorizontalPadding),
    )
    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier
            .padding(top = 8.dp, bottom = 16.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = Dimens.textHorizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        onboardingItemsPremium.forEach { item ->
            OnboardingCard(
                modifier = Modifier
                    .widthIn(max = 156.dp),
                contentModifier = Modifier,
                title = stringResource(item.title),
                text = stringResource(item.text),
                imageVector = item.icon,
            )
        }
    }
}

@Composable
private fun SettingSubscriptionSkeletonItem(
    modifier: Modifier = Modifier,
) {
    SettingItemLayout(
        modifier = modifier,
        isActive = false,
        // A skeleton is not a Tab stop.
        onClick = null,
        title = {
            SkeletonText(
                modifier = Modifier
                    .fillMaxWidth(0.45f),
                style = MaterialTheme.typography.titleSmall,
            )
        },
        price = {
            SkeletonText(
                modifier = Modifier
                    .fillMaxWidth(0.45f),
                style = MaterialTheme.typography.titleMedium,
            )
        },
    )
}

@Composable
private fun SettingSubscriptionItem(
    modifier: Modifier = Modifier,
    subscription: Subscription,
) {
    val context by rememberUpdatedState(LocalLeContext)
    val status = subscription.status
    SettingItemLayout(
        modifier = modifier,
        isActive = status is Subscription.Status.Active,
        onClick = {
            subscription.purchase(context)
        },
        title = {
            Text(subscription.title)
        },
        price = {
            val text = "${subscription.price} / ${subscription.periodFormatted}"
            Text(text)
        },
        content = {
            when (status) {
                is Subscription.Status.Inactive -> {
                    if (status.trialPeriodFormatted != null) {
                        FlatTextFieldBadge(
                            backgroundColor = MaterialTheme.colorScheme.infoContainer,
                            text = stringResource(
                                Res.string.pref_item_premium_status_free_trial_n,
                                status.trialPeriodFormatted,
                            ),
                        )
                    }
                }
                is Subscription.Status.Active -> {
                    FlatTextFieldBadge(
                        modifier = Modifier,
                        backgroundColor = MaterialTheme.colorScheme.primary,
                        text = stringResource(Res.string.pref_item_premium_status_active),
                        icon = Icons.Outlined.KeyguardPremium,
                    )
                    if (!status.willRenew) {
                        FlatTextFieldBadge(
                            backgroundColor = MaterialTheme.colorScheme.infoContainer,
                            text = stringResource(
                                Res.string.pref_item_premium_status_will_not_renew,
                            ),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun SettingProductItem(
    modifier: Modifier = Modifier,
    product: Product,
) {
    val context by rememberUpdatedState(LocalLeContext)
    val status = product.status
    SettingItemLayout(
        modifier = modifier,
        isActive = status is Product.Status.Active,
        onClick = {
            product.purchase(context)
        },
        title = {
            Text(product.title)
        },
        price = {
            Text(product.price)
        },
        content = {
            when (status) {
                is Product.Status.Inactive -> {
                    // Do nothing
                }
                is Product.Status.Active -> {
                    FlatTextFieldBadge(
                        modifier = Modifier,
                        backgroundColor = MaterialTheme.colorScheme.primary,
                        text = stringResource(Res.string.pref_item_premium_status_active),
                        icon = Icons.Outlined.KeyguardPremium,
                    )
                }
            }
        },
    )
}

@Composable
private fun SettingGroupLayout(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    GridLayout(
        modifier = modifier
            .padding(horizontal = Dimens.contentPadding),
        columns = 2,
        mainAxisSpacing = Dimens.contentPadding,
        crossAxisSpacing = Dimens.contentPadding,
    ) {
        content()
    }
}

@Composable
private fun SettingItemLayout(
    modifier: Modifier = Modifier,
    isActive: Boolean,
    onClick: (() -> Unit)?,
    title: @Composable ColumnScope.() -> Unit,
    price: @Composable ColumnScope.() -> Unit,
    content: (@Composable FlowRowScope.() -> Unit)? = null,
) {
    val backgroundShape = MaterialTheme.shapes.large
    val backgroundModifier = run {
        val tintColor = MaterialTheme.colorScheme
            .surfaceColorAtElevationSemi(1.dp)
        Modifier
            .background(tintColor)
    }
    val borderModifier = if (isActive) {
        Modifier
            .border(1.dp, MaterialTheme.colorScheme.primary, backgroundShape)
    } else Modifier
    Box(
        modifier = modifier
            .clip(backgroundShape)
            .then(backgroundModifier)
            .then(borderModifier),
        propagateMinConstraints = true,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize(),
            contentAlignment = Alignment.TopEnd,
        ) {
            Icon(
                Icons.Outlined.Star,
                modifier = Modifier
                    .size(128.dp)
                    .alpha(0.035f),
                contentDescription = null,
            )
        }
        val updatedOnClick by rememberUpdatedState(onClick)
        Column(
            modifier = Modifier
                .then(
                    if (onClick != null) {
                        Modifier
                            .clickable(role = Role.Button) {
                                updatedOnClick?.invoke()
                            }
                    } else {
                        Modifier
                    },
                )
                .padding(Dimens.contentPadding),
        ) {
            val localEmphasis = DefaultEmphasisAlpha
            val localTitleTextStyle = TextStyle(
                color = LocalContentColor.current
                    .combineAlpha(localEmphasis)
                    .combineAlpha(MediumEmphasisAlpha),
            )
            val localPriceTextStyle = TextStyle(
                color = LocalContentColor.current
                    .combineAlpha(localEmphasis),
            )
            CompositionLocalProvider(
                LocalTextStyle provides MaterialTheme.typography.titleSmall
                    .merge(localTitleTextStyle),
            ) {
                title()
            }
            Spacer(modifier = Modifier.height(8.dp))
            CompositionLocalProvider(
                LocalTextStyle provides MaterialTheme.typography.titleMedium
                    .merge(localPriceTextStyle),
            ) {
                price()
            }
            if (content != null) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    content()
                }
            }
        }
    }
}
