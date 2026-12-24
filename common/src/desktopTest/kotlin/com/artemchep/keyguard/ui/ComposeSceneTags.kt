@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.assertNotNull

/** The bounds in the root of the node with the test [tag]. */
internal fun ImageComposeScene.boundsOfTag(tag: String): Rect {
    val node = semanticsOwners
        .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        .firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    return assertNotNull(node, "No node with the tag $tag").boundsInRoot
}
