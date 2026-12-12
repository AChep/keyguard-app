package com.artemchep.keyguard.feature.decorator

import kotlin.test.Test
import kotlin.test.assertEquals

class PinyinTitleAppleTest {
    @Test
    fun mandarinInitialsUseTitleContextAndStripTones() {
        assertEquals("A", pinyinTitleSectionKey("爱奇艺"))
        assertEquals("B", pinyinTitleSectionKey("北京"))
        assertEquals("C", pinyinTitleSectionKey("重庆"))
        assertEquals("W", pinyinTitleSectionKey("微信"))
    }
}
