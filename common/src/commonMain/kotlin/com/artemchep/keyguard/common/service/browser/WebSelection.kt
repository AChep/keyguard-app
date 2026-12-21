package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.sharing.WebLimits

/** Reported attachment sizes can include encryption overhead. Only prepared sizes are authoritative. */
class WebSelection(
    rows: List<WebRow>,
    limits: WebLimits = WebLimits.local,
) {
    val maxFields = limits.fields
    val maxFiles = limits.files
    val sizeLimit = humanReadableByteCountBin(limits.fileBytes.toLong())
    val files = rows.count { it.bytes != null }
    val fields = rows.size - files
    val tooMany = files > maxFiles || fields > maxFields
    val canReview = rows.isNotEmpty() && !tooMany

    private val estimatedBytes = rows.fold(0L) { total, row ->
        val bytes = row.bytes?.coerceAtLeast(0L) ?: 0L
        total + bytes.coerceAtMost(Long.MAX_VALUE - total)
    }
    val overEstimate = estimatedBytes > limits.fileBytes
    val size = humanReadableByteCountBin(estimatedBytes)
}
