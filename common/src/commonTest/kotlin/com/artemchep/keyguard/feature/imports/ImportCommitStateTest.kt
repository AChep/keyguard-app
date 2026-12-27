package com.artemchep.keyguard.feature.imports

import com.artemchep.keyguard.common.service.imports.ImportPlan
import com.artemchep.keyguard.common.service.imports.importSkips
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ImportCommitStateTest {
    private val review = Step.Review(
        plan = ImportPlan(
            source = ImportPlan.Source(
                displayName = "Exporter",
                identifier = "com.example.exporter",
            ),
            sourceAccountCount = 1,
            folders = emptyList(),
            items = emptyList(),
            skips = importSkips(),
        ),
        sourcePackageName = "com.example.exporter",
        untitledLabel = UNTITLED,
    )

    @Test
    fun `two confirm callbacks can claim the review only once`() {
        val sink = ImportSteps(review) {}

        val importing = sink.claimCommit(review)?.review

        assertNotNull(importing)
        assertTrue(importing.importing)
        assertEquals(importing, sink.value)
        assertNull(sink.claimCommit(review))
        assertEquals(importing, sink.value)
    }

    @Test
    fun `cancel followed by a stale confirm does not start a commit`() {
        val sink = ImportSteps(review) {}

        assertTrue(sink.cancelReview(review))
        assertEquals(Step.Start, sink.value)
        assertNull(sink.claimCommit(review))
        assertEquals(Step.Start, sink.value)
    }

    @Test
    fun `confirm followed by a stale cancel keeps the commit claimed`() {
        val sink = ImportSteps(review) {}
        val importing = assertNotNull(sink.claimCommit(review)).review

        assertFalse(sink.cancelReview(review))
        assertEquals(importing, sink.value)
    }

    @Test
    fun `selection callback changes only the current unclaimed review`() {
        val itemReview = Step.Review(
            plan = review.plan.copy(
                items = listOf(item("First"), item("Second")),
            ),
            sourcePackageName = review.sourcePackageName,
            untitledLabel = review.untitledLabel,
        )
        val sink = ImportSteps(itemReview) {}

        assertTrue(sink.setReviewItemSelected(itemReview, index = 0, selected = false))
        val changed = assertIs<Step.Review>(sink.value)
        assertEquals(setOf(1), changed.selectedItemIndexes)

        // The callback captured by the old row cannot overwrite the newer step.
        assertFalse(sink.setReviewItemSelected(itemReview, index = 1, selected = false))
        assertEquals(changed, sink.value)

        val importing = assertNotNull(sink.claimCommit(changed)).review
        assertFalse(sink.setReviewItemSelected(importing, index = 1, selected = false))
        assertEquals(importing, sink.value)
    }

    @Test
    fun `a failed selection points to the exact row in the sorted review`() {
        val items = listOf(item("Zulu"), item("Alpha"), item("Zulu"), item("Bravo"))
        val selected = review.copy(
            plan = review.plan.copy(items = items),
            selectedItemIndexes = setOf(3, 2, 0),
        )
        val failed = assertNotNull(selected.failedItem(1))
        assertEquals("Zulu", failed.item.title)
        assertEquals(4, failed.position)
        assertEquals(2, selected.failedItem(2)?.position)
        assertNull(selected.failedItem(3))
        assertFalse("Zulu" in failed.toString())
    }

    @Test
    fun `a blank failed title uses the same fallback as the review`() {
        val selected = review.copy(
            plan = review.plan.copy(items = listOf(item(" "))),
            selectedItemIndexes = setOf(0),
        )
        assertEquals(UNTITLED, selected.failedItem(0)?.item?.title)
    }

    private fun item(title: String) = ImportPlan.Item(
        request = com.artemchep.keyguard.common.model.create.CreateRequest(
            title = title,
            now = kotlin.time.Instant.parse("2024-01-30T14:09:33Z"),
        ),
        folderKey = null,
    )
}

private const val UNTITLED = "(none)"
