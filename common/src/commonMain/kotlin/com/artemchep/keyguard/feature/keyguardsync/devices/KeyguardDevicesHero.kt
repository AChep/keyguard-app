package com.artemchep.keyguard.feature.keyguardsync.devices

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStage
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStagePhase
import com.artemchep.keyguard.feature.home.vault.component.ItemGroup
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.loading
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.skeleton.SkeletonItem
import com.artemchep.keyguard.ui.skeleton.SkeletonItemAvatar
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.stringResource

/** Space between the lowest node or label of a diagram and the status title. */
internal val DeviceStatusGap = 20.dp

private const val TITLE_PLACEHOLDER_WIDTH = 0.42f
private const val DETAIL_PLACEHOLDER_WIDTH = 0.28f
private const val PLACEHOLDER_ROWS = 3

/** A shared header for Devices, Linked devices and Sync. The diagram carries the connection colors. */
@Composable
internal fun KeyguardDevicesStatus(
    title: String,
    text: String? = null,
    detail: String? = null,
    health: KeyguardDevicesState.Health = KeyguardDevicesState.Health.NEUTRAL,
    diagram: @Composable () -> Unit,
) {
    DevicesStatusLayout(diagram) {
        DevicesStatusTitle(title, failed = health == KeyguardDevicesState.Health.ERROR)
        listOfNotNull(text, detail).forEach { line ->
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DevicesStatusTitle(
    title: String,
    failed: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val label = buildAnnotatedString {
        if (failed) {
            appendInlineContent("error")
            append('\u00a0')
        }
        append(title)
    }
    Text(
        text = label,
        modifier = Modifier.semantics {
            heading()
            liveRegion = LiveRegionMode.Polite
            // Exclude the decorative icon placeholder from the spoken heading.
            text = AnnotatedString(title)
        },
        inlineContent = mapOf(
            "error" to InlineTextContent(Placeholder(1.em, 1.em, PlaceholderVerticalAlign.TextCenter)) {
                Icon(
                    imageVector = Icons.Outlined.ErrorOutline,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    tint = colors.error,
                )
            },
        ),
        style = MaterialTheme.typography.titleLarge.copy(textDirection = TextDirection.Content),
        textAlign = TextAlign.Center,
        color = if (failed) colors.error else colors.onSurface,
    )
}

@Composable
private fun DevicesStatusLayout(
    diagram: @Composable () -> Unit,
    description: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        diagram()
        Column(
            modifier = Modifier.padding(horizontal = Dimens.contentPadding).widthIn(max = 440.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            description()
        }
    }
}

@Composable
internal fun KeyguardDevicesStatusSkeleton() {
    val loading = stringResource(Res.string.loading)
    Column(Modifier.clearAndSetSemantics { contentDescription = loading }) {
        DevicesStatusLayout(diagram = { DevicesDiagramSkeleton() }) {
            SkeletonText(
                modifier = Modifier.fillMaxWidth(TITLE_PLACEHOLDER_WIDTH),
                style = MaterialTheme.typography.titleLarge,
            )
            SkeletonText(
                modifier = Modifier.fillMaxWidth(DETAIL_PLACEHOLDER_WIDTH),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(16.dp))
        ItemGroup {
            repeat(PLACEHOLDER_ROWS) { item { SkeletonItem(avatar = SkeletonItemAvatar.SMALL) } }
        }
    }
}

@Composable
private fun DevicesDiagramSkeleton() {
    val color = LocalContentColor.current.combineAlpha(DisabledEmphasisAlpha)
    val node = Modifier.size(64.dp).background(color, CircleShape)
    Row(
        modifier = Modifier.height(MeshLineHeight).widthIn(max = 264.dp).fillMaxWidth().shimmer(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(node)
        Spacer(Modifier.weight(1f).height(2.dp).background(color))
        Spacer(node)
    }
}

/** Show the same pairing stage before the first link and when only this device remains. */
@Composable
internal fun KeyguardDevicesAloneHero(
    title: String,
    text: String,
) {
    KeyguardDevicesStatus(title = title, text = text) {
        KeyguardDevicesAloneDiagram()
    }
}

@Composable
internal fun KeyguardDevicesAloneDiagram(modifier: Modifier = Modifier) {
    PairingStage(phase = PairingStagePhase.IDLE, modifier = modifier.height(MeshLineHeight))
}
