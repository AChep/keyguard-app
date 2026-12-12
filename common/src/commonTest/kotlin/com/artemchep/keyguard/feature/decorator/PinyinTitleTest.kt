package com.artemchep.keyguard.feature.decorator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinyinTitleTest {
    @Test
    fun simplifiedChineseUsesPinyinWithScriptTakingPrecedence() {
        for (tag in listOf("zh", "zh-CN", "zh_SG", "zh-Hans", "zh-Hans-TW")) {
            assertTrue(usesPinyinSections(tag), tag)
        }
        for (tag in listOf("zh-TW", "zh-HK", "zh-MO", "zh-Hant", "zh-Hant-CN", "ja", "en-US", "ko")) {
            assertFalse(usesPinyinSections(tag), tag)
        }
    }

    @Test
    fun nonHanTitlesKeepTheirExistingSections() {
        assertEquals("A", pinyinTitleSectionKey("apple"))
        assertEquals("É", pinyinTitleSectionKey("école"))
        assertEquals("Я", pinyinTitleSectionKey("яблоко"))
        assertEquals("か", pinyinTitleSectionKey("かな"))
        for (title in listOf("", "123", "!test", "🔑", "\uD840")) {
            assertEquals("#", pinyinTitleSectionKey(title))
        }
    }
}
