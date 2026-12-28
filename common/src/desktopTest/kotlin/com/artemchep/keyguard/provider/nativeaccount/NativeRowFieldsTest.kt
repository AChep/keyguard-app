package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.item.Field
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.provider.nativeaccount.rows.rowRevisionDate
import com.artemchep.keyguard.provider.nativeaccount.rows.shownValue
import com.artemchep.keyguard.provider.nativeaccount.rows.shownValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class NativeRowFieldsTest {
    private val held = Id.parseHex("01")
    private val missing = Id.parseHex("02")
    private val deleted = Id.parseHex("03")
    private val item = ItemAnswer(
        fields = mapOf(
            FieldPath("/name") to winner(held, Shown.Value(held)),
            FieldPath("/notes") to winner(missing, Shown.NotReceived(missing)),
            FieldPath("/login") to winner(deleted, Shown.Deleted(deleted)),
        ),
        lacking = emptySet(),
        payloads = emptyMap(),
    )

    private fun winner(
        entry: Id,
        shown: Shown,
    ) = FieldAnswer(Field(entry, emptySet(), setOf(entry)), shown)

    @Test
    fun onlyVisibleFieldsOpenPayloadsAndOldValuesStayHidden() {
        val name = PayloadValue("/name", "Current")
        fun open(entry: Id): Map<String, PayloadValue> {
            assertEquals(held, entry)
            return mapOf(name.path to name, "/notes" to PayloadValue("/notes", "Earlier"))
        }
        assertEquals(listOf(name), item.shownValues(::open))
        assertEquals(name, item.shownValue(FieldPath("/name"), ::open))
        assertNull(item.shownValue(FieldPath("/notes"), ::open))
        assertNull(item.shownValue(FieldPath("/login"), ::open))
    }

    @Test
    fun theLatestWinnerCountsEvenIfItsPayloadIsMissingOrItDeletedTheField() {
        for (latest in listOf(missing, deleted)) {
            val times = mapOf(held to 1uL, missing to 2uL, deleted to 3uL, latest to 4uL)
            assertEquals(Instant.fromEpochMilliseconds(4), item.rowRevisionDate(times::get))
        }
        assertEquals(Instant.fromEpochMilliseconds(0), item.rowRevisionDate({ null }))
    }
}
