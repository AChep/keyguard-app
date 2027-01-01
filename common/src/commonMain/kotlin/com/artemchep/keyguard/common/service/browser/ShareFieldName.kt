package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.home.vault.search.engine.forEachPlatformGraphemeCluster

private const val FIELD_NAME_LIMIT = 512

/** Keep the full label for inspection and transfer, but never lay it out in the initial row. */
internal fun shareFieldNamePreview(label: String): String? {
    if (label.length <= FIELD_NAME_LIMIT || label.isBlank()) return null

    // Include the next code point so a grapheme that crosses the limit stays out of the preview.
    val end = if (label[FIELD_NAME_LIMIT].isHighSurrogate()) FIELD_NAME_LIMIT + 2 else FIELD_NAME_LIMIT + 1
    var boundary = 0
    forEachPlatformGraphemeCluster(label.take(end)) { _, after ->
        if (after <= FIELD_NAME_LIMIT) boundary = after
    }
    return label.take(boundary) + "…"
}
