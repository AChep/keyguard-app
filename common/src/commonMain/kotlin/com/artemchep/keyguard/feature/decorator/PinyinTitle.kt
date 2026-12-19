package com.artemchep.keyguard.feature.decorator

internal fun usesPinyinSections(languageTag: String): Boolean {
    val parts = languageTag.lowercase().split('-', '_')
    if (parts.first() != "zh") return false
    return when (parts.getOrNull(1)) {
        "hant", "tw", "hk", "mo" -> false
        else -> true
    }
}

internal fun pinyinTitleSectionKey(title: String): String {
    val first = title.firstOrNull() ?: return "#"
    val hanLength = when {
        first in '\u3400'..'\u4DBF' || first in '\u4E00'..'\u9FFF' || first in '\uF900'..'\uFAFF' -> 1
        // Supplementary CJK ideographs in planes 2 and 3.
        first in '\uD840'..'\uD88F' && title.hasSurrogatePairAt(0) -> 2
        else -> 0
    }
    return if (hanLength == 0) {
        titleSectionChar(first).toString()
    } else {
        // Keep the context for polyphonic characters, e.g. 重 in 重庆.
        pinyinIndexLabel(title)
            ?.takeIf { it.length == 1 && it[0] in 'A'..'Z' }
            ?: title.take(hanLength)
    }
}

internal expect fun pinyinIndexLabel(title: String): String?
