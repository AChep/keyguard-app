package com.artemchep.keyguard.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PriorityHigh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import com.artemchep.keyguard.common.model.DSyncStatus
import com.artemchep.keyguard.feature.auth.keyguard.pairing.drawUnitPath
import com.artemchep.keyguard.feature.auth.keyguard.pairing.toUnitPath
import com.artemchep.keyguard.platform.LocalAnimationFactor

// The check or the exclamation mark, relative to the shape.
private const val GLYPH_SCALE = 0.6f

/**
 * The sync status as a shape: a cookie when the vault is up to date, a
 * morphing loading indicator while it syncs, and a burst when it failed.
 * The shape tells the states apart without relying on color.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SyncStatusMark(
    status: DSyncStatus.State,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
) {
    val motionEnabled = LocalAnimationFactor > 0f
    val spatialSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
    val effectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    AnimatedContent(
        modifier = modifier
            .size(size),
        targetState = status,
        contentAlignment = Alignment.Center,
        transitionSpec = {
            val enter = fadeIn(effectsSpec) + scaleIn(spatialSpec, initialScale = 0.6f)
            val exit = fadeOut(effectsSpec) + scaleOut(spatialSpec, targetScale = 0.6f)
            enter togetherWith exit
        },
        label = "SyncStatusMark",
    ) { current ->
        if (current == DSyncStatus.State.SYNCING) {
            if (motionEnabled) {
                LoadingIndicator(
                    modifier = Modifier
                        .size(size),
                )
            } else {
                Icon(
                    modifier = Modifier
                        .size(size),
                    imageVector = Icons.Outlined.Sync,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else if (current == DSyncStatus.State.UP_TO_DATE || current == DSyncStatus.State.FAILED) {
            SyncStatusShape(
                failed = current == DSyncStatus.State.FAILED,
                size = size,
            )
        } else {
            Icon(
                modifier = Modifier.size(size),
                imageVector = if (current == DSyncStatus.State.DEVICE_ATTENTION) {
                    Icons.Outlined.ErrorOutline
                } else {
                    Icons.Outlined.Schedule
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SyncStatusShape(
    failed: Boolean,
    size: Dp,
) {
    val progress by animateFloatAsState(
        targetValue = if (failed) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "SyncStatusShapeProgress",
    )
    val containerColor by animateColorAsState(
        targetValue = if (failed) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "SyncStatusShapeContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (failed) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        },
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "SyncStatusShapeContent",
    )
    val morph = remember {
        Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst)
    }
    val path = remember { Path() }
    Box(
        modifier = Modifier
            .size(size)
            .drawBehind {
                drawUnitPath(
                    path = morph.toUnitPath(progress, path),
                    center = center,
                    size = this.size.minDimension,
                    color = containerColor,
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            modifier = Modifier
                .size(size * GLYPH_SCALE),
            imageVector = if (failed) Icons.Outlined.PriorityHigh else Icons.Outlined.Check,
            contentDescription = null,
            tint = contentColor,
        )
    }
}
