package com.artemchep.keyguard.feature.decorator

import android.icu.text.AlphabeticIndex
import java.util.Locale

private val pinyinIndex by lazy {
    AlphabeticIndex<Unit>(Locale.SIMPLIFIED_CHINESE).buildImmutableIndex()
}

internal actual fun pinyinIndexLabel(title: String): String? {
    val index = pinyinIndex
    return index.getBucket(index.getBucketIndex(title))?.label
}
