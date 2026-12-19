package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.presentation.editor.ConflictChoice
import kotlin.test.assertNotNull
import kotlin.test.assertNull

internal fun EditorController<*, *>.reviewDialog(): EditorReview.Dialog = assertNotNull(state.value.review?.dialog)

internal fun EditorController<*, *>.acceptSaved() {
    assertNotNull(state.value.review).open()
    val dialog = reviewDialog()
    assertNull(dialog.apply)
    dialog.items.forEach { dialog.choose(it.id, ConflictChoice.UseLatest) }
    assertNotNull(reviewDialog().apply)()
}
