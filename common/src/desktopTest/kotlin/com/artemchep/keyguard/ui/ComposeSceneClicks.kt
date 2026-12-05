package com.artemchep.keyguard.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

// Shared clicks for tests that drive an ImageComposeScene.
// They find the nodes with the queries of ComposeSceneSemantics.kt.

/** Clicks the merged node whose texts contain [text]. */
internal fun ImageComposeScene.clickText(text: String) {
    nodeWithText(text).click(text)
}

/** Clicks the option of the open menu whose texts contain [text]. */
internal fun ImageComposeScene.clickMenuOption(text: String) {
    assertNotNull(menuOption(text), "No menu option $text").click(text)
}

private fun SemanticsNode.click(text: String) {
    // A disabled clickable still has a click action.
    assertFalse(SemanticsProperties.Disabled in config, "$text is disabled")
    val click = config.getOrNull(SemanticsActions.OnClick)?.action
    assertTrue(assertNotNull(click, "No click action for $text").invoke())
}
