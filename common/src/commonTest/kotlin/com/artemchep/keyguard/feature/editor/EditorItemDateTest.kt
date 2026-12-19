package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.usecase.formatDateOrRaw
import com.artemchep.keyguard.common.util.toIsoLocalDateOrNull
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.home.vault.add.passportFields
import com.artemchep.keyguard.feature.home.vault.add.pickDate
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class EditorItemDateTest {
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
            val field = passportFields.single { it.id == "passport.issueDate" }
            val saved = field.write(CreateRequest(now = Instant.DISTANT_PAST), item.state.value.value.text)
            assertEquals(expected, saved.passport.issueDate, text)
        }
    }

    @Test
    fun `a padded date is shown formatted and the picker opens at it`() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val item = produceDateItem(" 2027-03-31", scope)

        assertEquals("medium:2027-03-31", item.state.value.text)
        assertEquals(LocalDate(2027, 3, 31), scope.pickDate(item.state.value).args.initialDate)
    }
}

private fun TestScope.produceDateItem(
    text: String,
    scope: AddStateTestScope = AddStateTestScope(backgroundScope),
): EditorItem.Date = with(scope) {
    EditorItem.Date.produceItem(
        handle = textFieldHandle("date", text),
        label = "date",
        dateFormatter = MediumDateFormatter,
    )
}
