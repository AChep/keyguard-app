package com.artemchep.keyguard.feature.auth.nativeaccount.review

import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.auth.nativeaccount.collections.nativePerson
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeShownNames
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeExcluded
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.unknown
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

class NativeReviewTest {
    @Test
    fun `a review distinguishes removed authors even when unnamed`() = runTest {
        val people = listOf(
            nativePerson("0a", "Ann"),
            nativePerson("0b", "Ann", active = false),
            nativePerson("0c", null, active = false),
            nativePerson("0d", null, active = false),
        )
        val screen = NativeFakeScreen()
        try {
            val names = screen.create().nativeShownNames(people, includeRemoved = true)
            assertEquals(
                listOf(
                    "generic_detail_pair:Ann,0a000000",
                    "generic_detail_pair:Ann,0b000000",
                    "generic_detail_pair:native_person_unnamed,0c000000",
                    "generic_detail_pair:native_person_unnamed,0d000000",
                ),
                people.map { names[it.id] },
            )
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun `every item and view field has a localized label`() {
        val format = FormatNames.V1
        (format.item.parts.keys + format.view.parts.keys + format.item.lists.keys).forEach {
            assertNotEquals(Res.string.unknown, reviewFieldLabel(it), it)
        }
        val unknown = Json.parseToJsonElement("""{"password":"hidden"}""")
        val preview = reviewText(
            path = "/unknown",
            value = unknown,
            folders = emptyMap(),
            dates = MediumDateFormatter,
            join = { _, _ -> error("Unexpected details") },
            label = { it.key },
        )
        assertNull(preview)
    }

    @Test
    fun `a failed read retries in place and collapsing clears the values`() = runTest {
        val state = MutableStateFlow<NativeReviewState>(NativeReviewState.Loading)
        val path = FieldPath("/name")
        val changes = List(200) {
            val id = Id.of(byteArrayOf(it.toByte()))
            NativeExcluded(id, id, id, Instant.fromEpochMilliseconds(0), listOf(path), emptySet())
        }
        var reads = 0
        val toggle = excludedToggle(this, state) {
            if (reads++ == 0) error("Unavailable")
            mapOf(path to "name")
        }
        state.value = NativeReviewState.Excluded(changes, MediumDateFormatter, null, toggle = toggle)
        fun current() = assertIs<NativeReviewState.Excluded>(state.value).also { assertSame(changes, it.changes) }
        val change = changes[150]
        toggle(change)
        assertTrue(current().loading)
        runCurrent()
        assertEquals(change.entry, current().expanded)
        assertNotNull(current().failure).retry()
        runCurrent()
        assertEquals("name", current().values[path])
        toggle(change)
        assertNull(current().expanded)
        assertTrue(current().values.isEmpty())
        assertEquals(2, reads)
    }
}
