package com.artemchep.keyguard.common.usecase.impl

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.feature.home.vault.search.MIN_SUGGESTION_WORD_LENGTH
import com.artemchep.keyguard.feature.home.vault.search.isCommonSuggestionWord

/** The display name, email domain and optional +tag contribute to fuzzy matches. */
internal fun DSecret.autofillTokens(): Set<String> = buildSet {
    fun addToken(value: String) {
        if (value.length < MIN_SUGGESTION_WORD_LENGTH) return
        val token = value.lowercase()
        if (!isCommonSuggestionWord(token) && token != "debug" && token != "release") {
            add(token)
        }
    }

    name.split(' ', '.', ',', '!', '_', ':', ';', '&', '(', ')', '[', ']').forEach(::addToken)
    val email = login?.username?.split('@') ?: return@buildSet
    if (email.size != 2) return@buildSet
    email[1].split('.').forEach(::addToken)
    val parts = email[0].split('+')
    if (parts.size == 2) {
        parts[1].split('.').forEach(::addToken)
    }
}
