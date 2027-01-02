@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.auth.nativeaccount.conflicts

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import com.artemchep.keyguard.common.model.DItemWaits
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewContent
import com.artemchep.keyguard.feature.auth.nativeaccount.review.NativeReviewState
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncContent
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncDevice
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.syncState
import com.artemchep.keyguard.feature.home.vault.component.VaultListItemText
import com.artemchep.keyguard.feature.home.vault.quicksearch.createVaultItem
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAlternative
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflict
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRead
import com.artemchep.keyguard.provider.nativeaccount.save.NativeReviewPayload
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRowKind
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_change_review_required_text
import com.artemchep.keyguard.res.native_conflicts_title
import com.artemchep.keyguard.test.MediumDateFormatter
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.ui.advanceTimeBy
import com.artemchep.keyguard.ui.focusedTexts
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import com.artemchep.keyguard.ui.nodeWithTextOrNull
import com.artemchep.keyguard.ui.press
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.withScene
import kotlinx.collections.immutable.persistentListOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeConflictsSceneTest {
    @Test
    fun theConflictBadgeIsPartOfTheItemAndDisappearsWhenResolved() {
        val row = mutableStateOf(createVaultItem("item").copy(hasConflicts = true))
        withScene({ VaultListItemText(item = row.value) }) {
            nodeWithText("Conflicting changes")
            row.value = row.value.copy(hasConflicts = false)
            advanceTimeBy(300)
            assertNull(nodeWithTextOrNull("Conflicting changes"))
        }
    }

    @Test
    fun syncShowsBothCountsAndEachOpensItsOwnList() {
        var conflicts = 0
        var waiting = 0
        val phone = syncDevice("Pixel 9", connected = true, statusText = "Connected now")
        val state = syncState(listOf(phone)).copy(
            itemWaits = DItemWaits.Waiting(1, false, true, false),
            onShowWaiting = { waiting++ },
            conflictCount = 2,
            onShowConflicts = { conflicts++ },
        )
        withScene({ NativeAccountSyncContent(Loadable.Ok(state)) }) {
            assertTrue("1 item" in nodeWithText("Items waiting").texts())
            assertTrue("2 items" in nodeWithText("Review conflicts").texts())
            click("Review conflicts")
            assertEquals(1, conflicts)
            assertEquals(0, waiting)
            click("Items waiting")
            assertEquals(1, waiting)
        }
    }

    @Test
    fun aKeyboardOpensOnlyTheChosenItemAndTheEmptyListStaysVisible() {
        var opened = false
        var retries = 0
        val rows = persistentListOf(
            NativeConflictsState.Row("a", "home", "Travel", "Household", DSecret.Type.Login, 2, true) { opened = true },
            NativeConflictsState.Row("b", "home", "Mail", null, DSecret.Type.Login, 1, false) {},
        )
        val state = mutableStateOf<NativeConflictsState>(NativeConflictsState.Ready(rows))
        withScene({ NativeConflictsScreen(state.value) }) {
            val row = nodeWithText("Travel")
            assertTrue("Household · 2 conflicting fields" in row.texts())
            assertTrue("View only" in row.texts())
            assertTrue("1 conflicting field" in nodeWithText("Mail").texts())
            repeat(5) { if ("Travel" !in focusedTexts()) press(Key.Tab) }
            press(Key.Enter)
            assertTrue(opened)
            state.value = NativeConflictsState.Empty
            advanceTimeBy(500)
            nodeWithText("No conflicts left")
            assertNull(nodeWithTextOrNull("Travel"))
            state.value = NativeConflictsState.Failed { retries++ }
            advanceTimeBy(500)
            assertNull(nodeWithTextOrNull("No conflicts left"))
            click("Retry")
            assertEquals(1, retries)
        }
    }

    @Test
    fun comparisonStartsCollapsedAndTheDialogDisappearsWhenTheChoiceBecomesStale() {
        var saved = false
        val state = mutableStateOf<NativeReviewState>(review(resolve = { _, _ -> saved = true }))
        withScene({ NativeReviewContent(state.value, Res.string.native_conflicts_title) }) {
            assertNull(nodeWithTextOrNull("First value"))
            assertNull(nodeWithTextOrNull("Keep this version"))
            click("Show versions")
            nodeWithText("First value")
            nodeWithText("Field deleted")
            assertEquals(2, mergedNodes().count { "Keep this version" in it.texts() })
            click("Keep this version")
            nodeWithText("Save this version as a new change? Other devices will receive it when they sync.")
            assertEquals(false, saved)
            state.value = NativeReviewState.Failed(Res.string.native_change_review_required_text) {}
            advanceTimeBy(500)
            assertNull(nodeWithTextOrNull("First value"))
            assertNull(nodeWithTextOrNull("Keep this version"))
            assertEquals(false, saved)
        }
    }

    @Test
    fun confirmingADeletionIdentifiesTheActionAndSavesOnlyTheChosenVersion() {
        var selected: Id? = null
        val state = review(resolve = { _, choice -> selected = choice })
        withScene({ NativeReviewContent(state, Res.string.native_conflicts_title) }) {
            click("Show versions")
            val remove = mergedNodes().last { "Keep this version" in it.texts() }
            assertTrue(remove.config[SemanticsActions.OnClick].action!!())
            advanceTimeBy(400)
            nodeWithText("Keep this field deleted? Other devices will receive this change when they sync.")
            assertNull(selected)
            val confirm = mergedNodes().last { "Keep this version" in it.texts() }
            assertTrue(confirm.config[SemanticsActions.OnClick].action!!())
            advanceTimeBy(400)
            assertEquals(state.fields.single().alternatives.single { it.deleted }.entry, selected)
        }
    }

    @Test
    fun savingFocusesTheNextFieldWithoutRevealingItAndAnnouncesTheLastSave() {
        val state = mutableStateOf<NativeReviewState>(review(savedAt = 0))
        withScene({ NativeReviewContent(state.value, Res.string.native_conflicts_title) }) {
            advanceTimeBy(500)
            nodeWithText("Travel")
            assertTrue("Notes" in focusedTexts())
            assertNull(nodeWithTextOrNull("First value"))
            state.value = NativeReviewState.Saved
            advanceTimeBy(500)
            nodeWithText("Version saved")
            assertNull(nodeWithTextOrNull("Travel"))
            assertNull(nodeWithTextOrNull("Show versions"))
        }
    }

    @Test
    fun theNextFieldGetsFocusEvenWhenTheHeadingFillsTheScreen() {
        val state = review(savedAt = 0, title = "Very long name\n".repeat(80))
        withScene({ NativeReviewContent(state, Res.string.native_conflicts_title) }) {
            advanceTimeBy(500)
            assertTrue("Notes" in focusedTexts())
            assertNull(nodeWithTextOrNull("First value"))
        }
    }

    @Test
    fun readOnlyAndIncompleteComparisonsHaveNoSaveAndOnlyMissingBytesOfferSync() {
        withScene({ NativeReviewContent(review(resolve = null), Res.string.native_conflicts_title) }) {
            click("Show versions")
            nodeWithText("First value")
            assertNull(nodeWithTextOrNull("Keep this version"))
        }
        var retries = 0
        var syncs = 0
        for (reason in listOf(NativeReviewPayload.Unavailable, NativeReviewPayload.Missing)) {
            val state = review(reason, refresh = { retries++ }, sync = { syncs++ })
            withScene({ NativeReviewContent(state, Res.string.native_conflicts_title) }) {
                click("Show versions")
                assertNull(nodeWithTextOrNull("Keep this version"))
                if (reason == NativeReviewPayload.Missing) {
                    nodeWithText("Not received yet")
                    click("Sync now")
                } else {
                    nodeWithText("Unavailable on this device")
                    assertNull(nodeWithTextOrNull("Sync now"))
                    click("Retry")
                }
            }
        }
        assertEquals(1, syncs)
        assertEquals(1, retries)
    }

    @Test
    fun missingVersionsAnnounceTheResultAndTheAppropriateDeviceTogether() {
        for (personal in listOf(false, true)) {
            val state = review(NativeReviewPayload.Missing, personal = personal, syncResult = true)
            withScene({ NativeReviewContent(state, Res.string.native_conflicts_title) }) {
                val notice = nodeWithText("Some versions are still missing.")
                val guidance = if (personal) {
                    "Open Keyguard on another of your devices with these changes and unlock the vault."
                } else {
                    "Open Keyguard on another device with these changes and unlock the vault."
                }
                assertTrue(guidance in notice.texts())
                assertEquals(LiveRegionMode.Polite, notice.config[SemanticsProperties.LiveRegion])
            }
        }
        val failed = review(NativeReviewPayload.Missing, syncResult = false)
        withScene({ NativeReviewContent(failed, Res.string.native_conflicts_title) }) {
            nodeWithText("Sync failed")
            assertNull(nodeWithTextOrNull("Some versions are still missing."))
        }
    }

    private fun ImageComposeScene.click(text: String) {
        assertTrue(nodeWithText(text).config[SemanticsActions.OnClick].action!!())
        advanceTimeBy(400)
    }

    private fun review(
        reason: NativeReviewPayload? = null,
        savedAt: Int? = null,
        title: String = "Travel",
        personal: Boolean = false,
        syncResult: Boolean? = null,
        refresh: () -> Unit = {},
        sync: (() -> Unit)? = null,
        resolve: ((NativeConflict, Id) -> Unit)? = { _, _ -> error("Unexpected save") },
    ): NativeReviewState.Conflicts {
        val id = Id.of(byteArrayOf(1))
        val other = Id.of(byteArrayOf(2))
        val versions = listOf(
            NativeAlternative(id, id, null, TEST_INSTANT, false, "\"First value\"", NativeReviewPayload.Held),
            NativeAlternative(
                other,
                other,
                null,
                TEST_INSTANT,
                reason == null,
                null,
                reason ?: NativeReviewPayload.Unavailable,
            ),
        )
        val path = if (personal) "/favorite" else "/notes"
        val field = NativeConflict(NativeRead(NativeRowKind.Cipher, "item", 2), personal, path, id, versions)
        return NativeReviewState.Conflicts(
            fields = listOf(field),
            savedAt = savedAt,
            title = title,
            names = emptyMap(),
            people = emptyMap(),
            dates = MediumDateFormatter,
            refresh = refresh,
            resolve = resolve,
            onSyncNow = sync,
            syncResult = syncResult,
        )
    }
}
