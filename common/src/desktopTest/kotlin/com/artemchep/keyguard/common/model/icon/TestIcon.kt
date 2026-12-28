package com.artemchep.keyguard.common.model.icon

import kotlin.io.encoding.Base64

/** A stored icon with these ARGB [pixels], in rows of [width]. */
internal fun testIcon(
    vararg pixels: Int,
    width: Int = pixels.size,
): String = Base64.encode(checkNotNull(encodeIcon(pixels, width, pixels.size / width)))
