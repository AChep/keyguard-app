package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import kotlinx.coroutines.flow.update

/** Typing can continue within a revision. A programmatic refresh retires the old control. */
internal fun TextFieldHandle.editAt(revision: Int): (String) -> Unit = { text ->
    sink.update { cell ->
        if (cell.revision == revision) cell.copy(text = text) else cell
    }
}
