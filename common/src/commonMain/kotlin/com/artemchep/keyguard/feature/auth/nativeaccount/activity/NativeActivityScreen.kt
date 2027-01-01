package com.artemchep.keyguard.feature.auth.nativeaccount.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddToQueue
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountEmpty
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountLoadError
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountShowMore
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.Section
import com.artemchep.keyguard.feature.home.vault.component.itemGroup
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_activity_empty
import com.artemchep.keyguard.res.native_activity_failed
import com.artemchep.keyguard.res.native_activity_help
import com.artemchep.keyguard.res.native_activity_more
import com.artemchep.keyguard.res.native_activity_title
import com.artemchep.keyguard.ui.AvatarBadgeIcon
import com.artemchep.keyguard.ui.AvatarBadgeSurface
import com.artemchep.keyguard.ui.EndOrBelowLayout
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.skeletonItems
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.monoFontFamily
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import com.artemchep.keyguard.ui.wizard.WizardPreview
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeActivityScreen(accountId: String) {
    NativeActivityContent(produceNativeActivityState(accountId))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeActivityContent(state: NativeActivityState) {
    val behavior = ToolbarBehavior.behavior()
    ScaffoldLazyColumn(
        modifier = Modifier.nestedScroll(behavior.nestedScrollConnection),
        topAppBarScrollBehavior = behavior,
        topBar = {
            LargeToolbar(
                title = { Text(stringResource(Res.string.native_activity_title)) },
                navigationIcon = { NavigationIcon() },
                scrollBehavior = behavior,
            )
        },
    ) {
        when (state) {
            NativeActivityState.Loading -> {
                item { SkeletonSection() }
                skeletonItems(avatar = SkeletonItemAvatar.LARGE)
            }

            is NativeActivityState.Failed -> item {
                NativeAccountLoadError(Res.string.native_activity_failed, state.retry)
            }

            is NativeActivityState.Content -> {
                if (state.days.isEmpty()) {
                    item { NativeAccountEmpty(Res.string.native_activity_empty) }
                }
                state.days.forEach { day ->
                    item { Section(modifier = Modifier.semantics { heading() }, text = day.date) }
                    itemGroup(day.rows, key = { it.id }) { row ->
                        ActivityEvent(row)
                    }
                }
                state.more?.let { more ->
                    item("more") {
                        NativeAccountShowMore(Res.string.native_activity_more, more)
                    }
                }
                if (state.days.isNotEmpty()) {
                    item("info") {
                        Text(
                            text = stringResource(Res.string.native_activity_help),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Dimens.textHorizontalPadding, vertical = 16.dp),
                            style = MaterialTheme.typography.bodySmall.withContentDirection(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActivityEvent(row: NativeActivityState.Row) {
    FlatItemSimpleExpressive(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        leading = { ActivityAvatar(row) },
        title = {
            if (LocalDensity.current.fontScale > MAX_INLINE_FONT_SCALE) {
                ActivityActor(row.actor)
                ActivityTime(row.time)
            } else {
                EndOrBelowLayout(
                    keepWords = true,
                    end = { ActivityTime(row.time) },
                ) { ActivityActor(row.actor) }
            }
        },
        text = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                val color = MaterialTheme.colorScheme.onSurfaceVariant
                Text(
                    text = row.description,
                    style = MaterialTheme.typography.bodyMedium.withContentDirection(),
                    color = color,
                )
                row.deviceId?.let {
                    Text(
                        text = "\u2066$it\u2069",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = monoFontFamily,
                        color = color,
                    )
                }
            }
        },
        enabled = true,
    )
}

@Composable
private fun ActivityActor(actor: String) {
    Text(
        text = actor,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun ActivityTime(time: String) {
    Text(
        text = time,
        style = MaterialTheme.typography.labelMedium.withContentDirection(),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ActivityAvatar(row: NativeActivityState.Row) {
    val avatar = row.avatar
    // A fixed-size avatar cannot fit two enlarged initials. The actor is always named alongside.
    if (avatar == null || LocalDensity.current.fontScale > MAX_INLINE_FONT_SCALE) {
        IconBox(main = row.icon)
        return
    }
    Box {
        NativePersonAvatarIcon(avatar.initials, avatar.accentSeed, row.active)
        AvatarBadgeSurface(
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp),
            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            AvatarBadgeIcon(imageVector = row.icon)
        }
    }
}

private const val MAX_INLINE_FONT_SCALE = 1.4f

@Preview
@Composable
private fun NativeActivityPreview() {
    WizardPreview {
        val you = NativePersonAvatar("YO", "you")
        val ann = NativePersonAvatar("AN", "ann")
        val rows = listOf(
            NativeActivityState.Row(
                "1",
                "You",
                "11:42 AM",
                "Gave Ann edit access to Family",
                Icons.Outlined.VpnKey,
                you,
            ),
            NativeActivityState.Row(
                "2",
                "Ann",
                "10:05 AM",
                "Added Pixel 9",
                Icons.Outlined.AddToQueue,
                ann,
                deviceId = "e45a8732",
            ),
            NativeActivityState.Row("3", "You", "9:57 AM", "Invited Ann", Icons.Outlined.PersonAdd, you),
        )
        NativeActivityContent(NativeActivityState.Content(listOf(NativeActivityState.Day("Dec 28, 2026", rows))))
    }
}
