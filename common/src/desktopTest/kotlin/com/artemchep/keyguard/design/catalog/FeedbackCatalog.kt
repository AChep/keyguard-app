package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.EmptySearchView
import com.artemchep.keyguard.feature.EmptyView
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.home.vault.component.SmartBadge
import com.artemchep.keyguard.ui.BetaBadge
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.FlatTextFieldBadge
import com.artemchep.keyguard.ui.InfoNote
import com.artemchep.keyguard.ui.InfoParagraph
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.StatusCard
import com.artemchep.keyguard.ui.icons.ShapedIcon
import com.artemchep.keyguard.ui.icons.ShapedIconSize
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonSection
import com.artemchep.keyguard.ui.skeleton.SkeletonTextField
import com.artemchep.keyguard.ui.skeleton.skeletonItemsPlacer
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.badgeContainer
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onOkContainer

private const val GROUP = "feedback"

internal val feedbackEntries = listOf(
    CatalogEntry("note", GROUP, "A colored message inside a list or a form.") { NoteSample() },
    CatalogEntry("info-note", GROUP, "Quiet guidance at the end of a screen.") { InfoNoteSample() },
    CatalogEntry("status-card", GROUP, "The state of a flow, as the first thing on a screen.") { StatusCardSample() },
    CatalogEntry("empty", GROUP, "A list without items, or a search without results.") { EmptySample() },
    CatalogEntry("skeletons", GROUP, "The shape of the content while it loads.") { SkeletonsSample() },
    CatalogEntry("loading", GROUP, "Work of unknown length that has no shape yet.") { LoadingSample() },
    CatalogEntry("badges", GROUP, "A count, a state or a tag next to other content.") { BadgesSample() },
)

@Composable
private fun NoteSample() = CatalogPage {
    FlatSimpleNote(type = SimpleNote.Type.OK, text = "The connection works.")
    FlatSimpleNote(type = SimpleNote.Type.INFO, text = "Changes apply the next time you unlock the vault.")
    FlatSimpleNote(
        type = SimpleNote.Type.WARNING,
        title = "The backup has no password",
        text = "Anyone who gets the file can read its attachments.",
    )
    FlatSimpleNote(
        type = SimpleNote.Type.ERROR,
        title = "Could not reach the server",
        text = "Check the address and try again.",
        trailing = {
            TextButton(onClick = {}) { Text("Retry") }
        },
    )
}

@Composable
private fun InfoNoteSample() = CatalogPage {
    InfoNote {
        InfoParagraph(
            title = "How it works",
            text = "Both devices show the same code. Compare them before you confirm.",
        )
        InfoParagraph(
            title = "What leaves this device",
            text = "Only the items that you pick, encrypted for the other device.",
        )
    }
    Spacer(Modifier.height(32.dp))
    InfoNote(warning = true) {
        InfoParagraph(title = "Make sure that nobody watches your screen.")
    }
}

@Composable
private fun StatusCardSample() = CatalogPage {
    StatusCard(
        icon = {
            KeyguardLoadingIndicator(
                modifier = Modifier.size(ShapedIconSize),
                contained = true,
            )
        },
        title = "Waiting for the other device",
        text = "Open Keyguard there and scan the code.",
    )
    Spacer(Modifier.height(16.dp))
    StatusCard(
        icon = {
            ShapedIcon(
                icon = Icons.Outlined.Check,
                containerColor = MaterialTheme.colorScheme.okContainer,
                contentColor = MaterialTheme.colorScheme.onOkContainer,
            )
        },
        title = "Items received",
        text = "12 items are in your vault now.",
    )
}

@Composable
private fun EmptySample() = CatalogPage {
    EmptyView()
    EmptySearchView()
}

@Composable
private fun SkeletonsSample() = CatalogPage {
    skeletonItemsPlacer(count = 3) { _, shapeState ->
        SkeletonItem(avatar = SkeletonItemAvatar.LARGE, shapeState = shapeState)
    }
    SkeletonSection()
    skeletonItemsPlacer(count = 2) { _, shapeState ->
        SkeletonItem(shapeState = shapeState)
    }
    Spacer(Modifier.height(16.dp))
    SkeletonTextField(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.fieldHorizontalPadding),
    )
}

@Composable
private fun LoadingSample() = CatalogPage {
    BadgeSample("In a list or a button") {
        KeyguardLoadingIndicator()
    }
    BadgeSample("contained = true, on its own") {
        KeyguardLoadingIndicator(contained = true)
    }
}

@Composable
private fun BadgesSample() = CatalogPage {
    BadgeSample("Badge: a count on an icon") {
        BadgedBox(
            badge = {
                Badge(containerColor = MaterialTheme.colorScheme.badgeContainer) { Text("12") }
            },
        ) {
            Icon(Icons.Outlined.Cloud, contentDescription = null)
        }
    }
    BadgeSample("BetaBadge: a feature that can still change") {
        BetaBadge()
    }
    BadgeSample("FlatTextFieldBadge: a state, colored by type") {
        FlatTextFieldBadge(type = TextFieldModel.Vl.Type.SUCCESS, text = "Verified")
        FlatTextFieldBadge(type = TextFieldModel.Vl.Type.WARNING, text = "Unsecure")
        FlatTextFieldBadge(type = TextFieldModel.Vl.Type.ERROR, text = "Expired")
    }
    BadgeSample("SmartBadge: a thing that belongs to the row") {
        SmartBadge(
            icon = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
            title = "recovery-codes.txt",
            text = "2 KB",
        )
    }
}

@Composable
private fun ColumnScope.BadgeSample(
    title: String,
    badges: @Composable () -> Unit,
) {
    FieldNote(title)
    FlowRow(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        badges()
    }
}
