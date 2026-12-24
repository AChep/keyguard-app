package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.editor.model.EditorOwnership
import com.artemchep.keyguard.ui.DefaultEmphasisAlpha
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.KeyguardOrganization
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.shimmer.shimmer
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.isDark
import com.artemchep.keyguard.ui.theme.toColor

internal const val OWNERSHIP_ACCOUNT_WEIGHT = 1.5f

@Composable
private fun OwnershipLabel(element: EditorOwnership.Element) {
    element.items.forEach {
        key(it.key) {
            Column(
                modifier = Modifier
                    .heightIn(min = 32.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = it.title,
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (it.text != null) {
                    Text(
                        text = it.text,
                        color = LocalContentColor.current
                            .combineAlpha(MediumEmphasisAlpha),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun OwnershipRow(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    element: EditorOwnership.Element,
) {
    OwnershipRow(
        modifier = modifier,
        leading = {
            Icon(
                imageVector = icon,
                contentDescription = null,
            )
        },
        element = element,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OwnershipRow(
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit,
    element: EditorOwnership.Element,
) {
    val alpha = if (!element.readOnly) DefaultEmphasisAlpha else DisabledEmphasisAlpha
    Row(
        modifier = modifier
            .heightIn(min = 32.dp)
            .alpha(alpha),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(16.dp),
            ) {
                leading()
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OwnershipLabel(element = element)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OwnershipRowSkeleton(
    modifier: Modifier = Modifier,
    fraction: Float = 1f,
) {
    Row(
        modifier = modifier
            .heightIn(min = 32.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp),
            contentAlignment = Alignment.Center,
        ) {
            val contentColor = LocalContentColor.current
                .combineAlpha(DisabledEmphasisAlpha)
            Box(
                modifier = Modifier
                    .shimmer()
                    .size(16.dp)
                    .clip(MaterialTheme.shapes.small)
                    .background(contentColor),
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier
                    .heightIn(min = 32.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                SkeletonText(
                    modifier = Modifier
                        .fillMaxWidth(fraction),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
fun EditorOwnershipToolbar(
    modifier: Modifier = Modifier,
    account: EditorOwnership.Element? = null,
    organization: EditorOwnership.Element? = null,
    collection: EditorOwnership.Element? = null,
    folder: EditorOwnership.Element? = null,
    onClick: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(editorFieldPadding)
            .clip(MaterialTheme.shapes.medium)
            .then(
                if (onClick != null) {
                    Modifier
                        .clickable(
                            role = Role.Button,
                            onClick = onClick,
                        )
                } else {
                    Modifier
                },
            )
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (account != null) {
                OwnershipRow(
                    modifier = Modifier
                        .weight(OWNERSHIP_ACCOUNT_WEIGHT),
                    leading = {
                        val accentColors = account.items.firstOrNull()
                            ?.accentColors
                            ?: return@OwnershipRow
                        val backgroundColor = if (MaterialTheme.colorScheme.isDark) {
                            accentColors.dark
                        } else {
                            accentColors.light
                        }.toColor()
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .background(backgroundColor, CircleShape),
                        )
                    },
                    element = account,
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            if (folder != null) {
                OwnershipRow(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    icon = Icons.Outlined.Folder,
                    element = folder,
                )
            }
        }
        ExpandedIfNotEmpty(
            valueOrNull = organization,
        ) { org ->
            OwnershipRow(
                modifier = Modifier
                    .padding(end = 8.dp),
                icon = Icons.Outlined.KeyguardOrganization,
                element = org,
            )
        }
        ExpandedIfNotEmpty(
            valueOrNull = collection,
        ) { col ->
            OwnershipRow(
                modifier = Modifier
                    .padding(end = 8.dp),
                icon = Icons.Outlined.KeyguardCollection,
                element = col,
            )
        }
    }
}
