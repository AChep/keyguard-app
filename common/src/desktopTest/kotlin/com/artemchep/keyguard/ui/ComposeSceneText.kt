@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)

package com.artemchep.keyguard.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.text.TextLayoutResult
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// How a text of an ImageComposeScene is laid out.

/** The node of the [text] alone, also where a row reads it out with others. */
internal fun ImageComposeScene.textNode(text: String): SemanticsNode = semanticsOwners
    .flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    .single { text in it.texts() }

/** Asserts that the [node] shows all of its text, and splits no word between two lines. */
internal fun assertWhole(node: SemanticsNode) {
    val layouts = mutableListOf<TextLayoutResult>()
    node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
    val layout = layouts.single()
    val text = layout.layoutInput.text.text
    assertFalse(layout.isLineEllipsized(layout.lineCount - 1), "$text is cut")
    for (line in 0 until layout.lineCount - 1) {
        val end = layout.getLineEnd(line)
        assertTrue(text[end - 1].isWhitespace() || text[end].isWhitespace(), "$text is split at $end")
    }
}
