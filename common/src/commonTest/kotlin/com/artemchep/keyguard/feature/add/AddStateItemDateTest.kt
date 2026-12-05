package com.artemchep.keyguard.feature.add

import com.artemchep.keyguard.common.usecase.formatDateOrRaw
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.pickDate
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddStateItemDateTest {
    @Test
    fun `a full ISO date is shown formatted`() {
        listOf(
            "2027-03-31",
            " 2027-03-31",
            "2027-03-31\n",
        ).forEach { text ->
            assertEquals(LocalDate(2027, 3, 31), text.toIsoLocalDateOrNull(), text)
            assertEquals("medium:2027-03-31", MediumDateFormatter.formatDateOrRaw(text), text)
        }
    }

    @Test
    fun `text that is not a full ISO date is shown as it is`() {
        listOf(
            "",
            "  ",
            "31/03/2027",
            "2027-03",
            "2027-02-30",
            "2027-03-31T00:00:00Z",
        ).forEach { text ->
            assertNull(text.toIsoLocalDateOrNull(), text)
            assertEquals(text, MediumDateFormatter.formatDateOrRaw(text), text)
        }
    }

    @Test
    fun `blank text saves as null and other text as it is`() = runTest {
        listOf(
            "" to null,
            "  " to null,
            "2027-03-31" to "2027-03-31",
            " 2027-03-31" to " 2027-03-31",
            "31/03/2027" to "31/03/2027",
        ).forEach { (text, expected) ->
            val item = produceDateItem(text)
            assertEquals(expected, item.state.populator(null, item.state.flow.value), text)
        }
    }

    @Test
    fun `a padded date is shown formatted and the picker opens at it`() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val item = produceDateItem(" 2027-03-31", scope)

        assertEquals("medium:2027-03-31", item.state.flow.value.text)
        assertEquals(LocalDate(2027, 3, 31), scope.pickDate(item.state.flow.value).args.initialDate)
    }
}

/** A date item whose request is the value it saves. */
private fun TestScope.produceDateItem(
    text: String,
    scope: AddStateTestScope = AddStateTestScope(backgroundScope),
): AddStateItem.Date<String?> = with(scope) {
    AddStateItem.Date.produceItem(
        key = "date",
        label = "date",
        initialValue = text,
        dateFormatter = MediumDateFormatter,
        populator = { it },
    )
}
