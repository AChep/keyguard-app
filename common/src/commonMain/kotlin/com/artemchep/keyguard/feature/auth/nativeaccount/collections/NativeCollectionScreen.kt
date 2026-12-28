package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.HERO_TINT
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePeopleStack
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatSurfaceExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceBadge
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.more_actions
import com.artemchep.keyguard.res.native_access_change_action
import com.artemchep.keyguard.res.native_collection_readers_text
import com.artemchep.keyguard.ui.DropdownMenuItemFlat
import com.artemchep.keyguard.ui.DropdownPill
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCipher
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeCollectionScreen(
    accountId: String,
    collectionId: String,
) {
    val loadableState = produceNativeCollectionScreenState(
        accountId = accountId,
        collectionId = collectionId,
    )
    NativeCollectionContent(
        loadableState = loadableState,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeCollectionContent(loadableState: Loadable<NativeCollectionState>) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val state = loadableState.getOrNull()
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = state?.name.orEmpty(),
                    )
                },
                navigationIcon = {
                    NavigationIcon()
                },
                actions = {
                    if (state != null) {
                        NativeCollectionOptions(state)
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        if (state == null) {
            items(2) { SkeletonItem() }
        } else {
            nativeCollectionBody(state)
        }
    }
}

/** The menu of the collection; a collection this person can only view has none. */
@Composable
private fun NativeCollectionOptions(state: NativeCollectionState) {
    if (state.actions.isEmpty()) return
    OptionsButton(
        enabled = !state.busy,
        contentDescription = stringResource(Res.string.more_actions),
    ) {
        state.actions.forEach { action ->
            DropdownMenuItemFlat(
                action = action,
            )
        }
    }
}

private fun LazyListScope.nativeCollectionBody(state: NativeCollectionState) {
    item("header") {
        Column {
            NativeCollectionHeader(state)
            Section(divider = false)
        }
    }
    item("items") {
        FlatItemSimpleExpressive(
            elevation = 1.dp,
            leading = {
                Icon(
                    imageVector = Icons.Outlined.KeyguardCipher,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            title = {
                Text(
                    text = state.itemsText,
                )
            },
            trailing = if (state.onItems != null) {
                // composable
                { ChevronIcon() }
            } else {
                null
            },
            // Off as well while a change is under way: its review would show over the items.
            onClick = state.onItems.takeUnless { state.busy },
            enabled = !state.busy || state.onItems == null,
        )
    }
    // The header already says that only this device's person can read it.
    if (!state.shared) return
    item("people") {
        Section(divider = false)
    }
    itemGroup(state.people, key = { it.id }) { person ->
        NativeCollectionPersonItem(
            person = person,
            busy = state.busy,
        )
    }
    item("info") {
        InfoNote(
            modifier = Modifier
                .padding(vertical = 20.dp),
        ) {
            Text(
                text = stringResource(Res.string.native_collection_readers_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
                    .combineAlpha(MediumEmphasisAlpha),
            )
        }
    }
}

/** Who can read the collection: their avatars and how many they are, or a lock. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NativeCollectionHeader(state: NativeCollectionState) {
    val colors = MaterialTheme.colorScheme
    FlatSurfaceExpressive(
        backgroundColor = if (state.shared) {
            lerp(colors.surfaceContainerLow, colors.primaryContainer, HERO_TINT)
        } else {
            colors.surfaceContainerHigh
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
        ) {
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (state.shared) {
                    NativePeopleStack(
                        avatars = state.people.map { it.avatar },
                        large = true,
                    )
                } else {
                    ShapedIcon(
                        icon = Icons.Outlined.Lock,
                        containerColor = colors.secondaryContainer,
                        contentColor = colors.onSecondaryContainer,
                        size = 44.dp,
                    )
                }
                state.onGiveAccess?.let { action ->
                    NativeCollectionHeaderButton(
                        action = action,
                        enabled = !state.busy,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                modifier = Modifier
                    .semantics { heading() },
                text = state.title,
                style = MaterialTheme.typography.titleLarge,
            )
        }
    }
}

@Composable
private fun NativeCollectionHeaderButton(
    action: FlatItemAction,
    enabled: Boolean,
) {
    Button(
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.primary,
        ),
        contentPadding = PaddingValues(start = 14.dp, end = 18.dp),
        enabled = enabled,
        onClick = {
            action.onClick?.invoke()
        },
    ) {
        action.icon?.let { icon ->
            Icon(
                modifier = Modifier
                    .size(20.dp),
                imageVector = icon,
                contentDescription = null,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = textResource(action.title),
        )
    }
}

/** A person who can read the collection, and what they may do in it. */
@Composable
private fun NativeCollectionPersonItem(
    person: NativeCollectionState.Person,
    busy: Boolean,
) {
    val levels = if (busy) persistentListOf() else person.levels
    val changeLabel = stringResource(Res.string.native_access_change_action)
    FlatDropdownSimpleExpressive(
        elevation = 1.dp,
        leading = {
            NativePersonAvatarIcon(
                initials = person.avatar.initials,
                accentSeed = person.avatar.accentSeed,
                active = true,
            )
        },
        content = {
            EndOrBelowLayout(
                end = { NativeCollectionPersonLevel(person, enabled = !busy) },
                keepWords = true,
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
            ) {
                FlatItemTextContent(
                    title = { NativeCollectionPersonTitle(person) },
                )
            }
        },
        dropdown = levels,
        enabled = true,
        rowModifier = if (levels.isNotEmpty()) {
            Modifier.semantics { onClick(label = changeLabel, action = null) }
        } else {
            Modifier
        },
    )
}

@Composable
private fun NativeCollectionPersonTitle(person: NativeCollectionState.Person) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            modifier = Modifier
                .weight(1f, fill = false),
            text = person.name,
            fontWeight = FontWeight.SemiBold,
        )
        person.badge?.let { badge ->
            KeyguardDeviceBadge(
                text = badge,
            )
        }
    }
}

@Composable
private fun NativeCollectionPersonLevel(
    person: NativeCollectionState.Person,
    enabled: Boolean,
) {
    if (person.levels.isNotEmpty()) {
        DropdownPill(
            text = person.level,
            enabled = enabled,
        )
    } else {
        Text(
            text = person.level,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
