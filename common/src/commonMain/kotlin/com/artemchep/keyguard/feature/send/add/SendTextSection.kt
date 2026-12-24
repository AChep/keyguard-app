package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.editor.switchItem
import com.artemchep.keyguard.feature.editor.textItem
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

internal suspend fun RememberStateFlowScope.produceTextSection(form: SendForm): List<EditorItem> = listOf(
    textItem(form.controls, SendFields.text),
    switchItem(SendFields.hidden, form.hidden),
)
