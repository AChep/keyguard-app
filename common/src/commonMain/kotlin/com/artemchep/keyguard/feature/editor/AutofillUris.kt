package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.editor.model.EditorItem
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toPersistentList

/** Regular expressions cannot serve as domain hints for an email or username generator. */
fun collectAutofillUris(items: List<EditorItem>): ImmutableList<String> = items
    .filterIsInstance<EditorItem.Url>()
    .mapNotNull { item ->
        val state = item.state.value
        state.text.text.takeUnless { state.matchType == DSecret.Uri.MatchType.RegularExpression }
    }
    .toPersistentList()
