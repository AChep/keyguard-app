package com.artemchep.keyguard.common.model

/**
 * The largest attachment, in bytes, that the setting to keep every
 * attachment offline makes a copy of. SI units, as the sizes of the
 * attachments are shown.
 */
object AttachmentsOfflineMaxSize {
    const val DEFAULT = 8_000_000L

    const val NO_LIMIT = Long.MAX_VALUE

    val variants: List<Long> = listOf(
        1_000_000L,
        8_000_000L,
        32_000_000L,
        128_000_000L,
        512_000_000L,
        NO_LIMIT,
    )
}
