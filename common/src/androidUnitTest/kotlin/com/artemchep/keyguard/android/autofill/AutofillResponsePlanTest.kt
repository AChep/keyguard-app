package com.artemchep.keyguard.android.autofill

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutofillResponsePlanTest {
    @Test
    fun `an indexed hit still offers unlock even when manual selection is off`() {
        for (manual in listOf(false, true)) {
            val plan = AutofillResponsePlan(
                locked = true,
                ownApp = false,
                hasSuggestions = true,
                manualSelection = manual,
                inlineMax = 3,
            )
            assertEquals(AutofillPicker.UNLOCK, plan.picker)
            assertEquals(2, plan.inlineSuggestionLimit)
            assertEquals(2, plan.pickerInlineIndex(2))
            // Use the next available slot if fewer datasets could be built.
            assertEquals(1, plan.pickerInlineIndex(1))
            assertEquals(0, plan.pickerInlineIndex(0))
        }
    }

    @Test
    fun `one inline slot can show a login while the menu still offers unlock`() {
        val plan = AutofillResponsePlan(
            locked = true,
            ownApp = false,
            hasSuggestions = true,
            manualSelection = false,
            inlineMax = 1,
        )
        assertEquals(1, plan.inlineSuggestionLimit)
        assertNull(plan.pickerInlineIndex(1))
        assertEquals(AutofillPicker.UNLOCK, plan.picker)
        assertEquals(0, plan.pickerInlineIndex(0))
    }

    @Test
    fun `without suggestions the picker opens the vault even without inline support`() {
        for (locked in listOf(true, false)) {
            val plan = AutofillResponsePlan(
                locked = locked,
                ownApp = false,
                hasSuggestions = false,
                manualSelection = false,
                inlineMax = 0,
            )
            assertEquals(if (locked) AutofillPicker.UNLOCK else AutofillPicker.SELECT, plan.picker)
            assertEquals(0, plan.inlineSuggestionLimit)
            assertNull(plan.pickerInlineIndex(0))
        }
    }

    @Test
    fun `open vault honors manual selection and never offers a picker in Keyguard itself`() {
        fun plan(
            manual: Boolean,
            ownApp: Boolean = false,
        ) = AutofillResponsePlan(
            locked = false,
            ownApp = ownApp,
            hasSuggestions = true,
            manualSelection = manual,
            inlineMax = 2,
        )
        assertNull(plan(manual = false).picker)
        assertEquals(2, plan(manual = false).inlineSuggestionLimit)
        assertEquals(AutofillPicker.MANUAL, plan(manual = true).picker)
        assertEquals(1, plan(manual = true).inlineSuggestionLimit)
        assertNull(plan(manual = true, ownApp = true).picker)
        assertEquals(2, plan(manual = true, ownApp = true).inlineSuggestionLimit)
    }
}
