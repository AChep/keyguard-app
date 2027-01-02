package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.common.exception.NativeFileTooLargeException
import com.artemchep.keyguard.common.exception.NativeItemConflictException
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.localization.resolveText
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_FILE_MAX_BYTES
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.changepassword_native_accounts_need_attention_plural
import com.artemchep.keyguard.res.error_file_must_be_n_or_smaller
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.res.native_history_more_changes_plural
import com.artemchep.keyguard.res.native_key_protection_title
import com.artemchep.keyguard.res.native_sync_mailbox_remaining_plural
import com.artemchep.keyguard.res.native_sync_over_limit_reset_text
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class NativeAccountStringsTest {
    private val translator = TranslatorScope.of(LeContext())

    @Test
    fun streamingLimitMatchesThePicker() = runTest {
        val limit = humanReadableByteCountSI(NATIVE_FILE_MAX_BYTES)
        val picker = translator.translate(Res.string.error_file_must_be_n_or_smaller, limit)
        val error = NativeFileTooLargeException()
        assertEquals(picker, getErrorReadableMessage(error, translator).title)
        assertEquals(picker, error.title.resolveText())
    }

    @Test
    fun conflictMessageUsesTheTranslatedAction() = runTest {
        val error = NativeItemConflictException()
        val title = getErrorReadableMessage(error, translator).title
        assertContains(title, translator.translate(Res.string.native_conflicts_title))
        assertEquals(title, error.title.resolveText())
    }

    @Test
    fun remainingDeliveriesAndAdditionalChangesEachTakeOneCount() = runTest {
        for (count in listOf(0, 1, 2, 5, 21)) {
            val more = translator.translate(Res.plurals.native_history_more_changes_plural, count, count)
            val remaining = translator.translate(Res.plurals.native_sync_mailbox_remaining_plural, count, count)
            assertEquals(if (count == 1) "1 more change" else "$count more changes", more)
            val noun = if (count == 1) "delivery" else "deliveries"
            assertEquals("$count $noun still on the relay", remaining)
        }
        assertContains(translator.translate(Res.string.native_sync_over_limit_reset_text), "midnight UTC")
    }

    @Test
    fun passwordWarningIncludesTheCountAndSectionTitle() = runTest {
        val section = translator.translate(Res.string.native_key_protection_title)
        for (count in listOf(1, 2, 21)) {
            val message = translator.translate(
                Res.plurals.changepassword_native_accounts_need_attention_plural,
                count,
                count,
                section,
            )
            assertContains(message, count.toString())
            assertContains(message, section)
        }
    }
}
