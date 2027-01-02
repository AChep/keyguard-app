package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryFields
import com.artemchep.keyguard.provider.nativeaccount.store.StoredWhat
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeHistoryTextTest {
    private val translator = TranslatorScope.of(LeContext())

    @Test
    fun listElementsAndTheirOrderingAreOneFamilyAndADeletionIsDistinct() = runTest {
        val shown = text(
            set = listOf("/links", "/login/password", "/notes", "/tags/red", "/tags/blue", "/tags"),
            del = listOf("/links/private-id"),
        )
        assertEquals("Changed · Password, Notes · \u20682 more changes\u2069", shown.summary)
        assertEquals(listOf("Removed · Link", "Changed · Tags"), shown.details)
    }

    @Test
    fun onlyDistinctFieldsBeyondThePreviewContributeToTheCount() = runTest {
        val fields = listOf("/login/username", "/identity/username", "/login/totp")
        val summary = "Changed · Username, Authenticator key"
        assertEquals(summary, text(set = fields).summary)
        val more = text(set = fields + "/passwordHistory/entry")
        assertEquals("$summary · \u20681 more change\u2069", more.summary)
        assertEquals(listOf("Changed · Password history"), more.details)
    }

    @Test
    fun onlyThePersonalLayoutRecognizesFavoritesAndAlertTypesAreCollapsed() = runTest {
        val paths = listOf("/favorite", "/ignoredAlerts/duplicate", "/ignoredAlerts/weakSshKey")
        val private = text(set = paths, personal = true)
        assertEquals("Changed · Favorite status, Ignored alerts", private.summary)
        assertTrue(private.details.isEmpty())
        assertEquals("Other fields", text(set = paths).summary)
        assertEquals("Other fields", text(set = listOf("/login/password"), personal = true).summary)
    }

    @Test
    fun aDateFieldDoesNotImplyThatThisWasTheFirstEdit() = runTest {
        assertEquals("Changed · Creation date", text(set = listOf("/createdDate")).summary)
        val dates = text(set = listOf("/deletedDate", "/archivedDate", "/login/passwordRevisionDate"))
        assertEquals("Changed · Date deleted, Date archived · \u20681 more change\u2069", dates.summary)
        assertEquals(listOf("Changed · Password last modified"), dates.details)
    }

    @Test
    fun unfamiliarPathsAndReplacedEntryIdsDoNotReachTheTimeline() = runTest {
        val unknown = listOf("/future/secret", "/future/second", "/notes/private", "not a pointer")
        val shown = text(set = unknown, del = listOf("/unknown/removal"))
        assertEquals("Other fields", shown.summary)
        assertTrue(shown.details.isEmpty())
        val mixed = text(set = listOf("/login/username"), del = listOf("/login/password"))
        assertEquals("Changed · Username\nRemoved · Password", mixed.summary)
        assertEquals("Removed · Password", text(del = listOf("/login/password")).summary)
    }

    private suspend fun text(
        set: List<String> = emptyList(),
        del: List<String> = emptyList(),
        personal: Boolean = false,
    ): NativeHistoryText {
        val what = StoredWhat(set, del, listOf("private-replaced-id"))
        return translator.nativeHistoryText(NativeHistoryFields.of(what, personal))
    }
}
