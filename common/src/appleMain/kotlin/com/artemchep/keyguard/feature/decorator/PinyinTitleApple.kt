@file:OptIn(kotlinx.cinterop.BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package com.artemchep.keyguard.feature.decorator

import platform.Foundation.NSString
import platform.Foundation.NSStringTransformMandarinToLatin
import platform.Foundation.NSStringTransformStripCombiningMarks
import platform.Foundation.create
import platform.Foundation.stringByApplyingTransform

internal actual fun pinyinIndexLabel(title: String): String? {
    val latin = NSString.create(string = title)
        .stringByApplyingTransform(NSStringTransformMandarinToLatin, reverse = false)
        ?: return null
    val first = latin.firstOrNull()?.uppercaseChar()
    return if (first != null && first in 'A'..'Z') {
        first.toString()
    } else {
        NSString.create(string = latin)
            .stringByApplyingTransform(NSStringTransformStripCombiningMarks, reverse = false)
            ?.firstOrNull()
            ?.uppercaseChar()
            ?.toString()
    }
}
