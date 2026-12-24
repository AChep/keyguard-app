package com.artemchep.keyguard.common.model

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinCodeTest {
    @Test
    fun digitsUpToMaxLengthArePinCodes() {
        assertTrue("1234".isPinCode())
        assertTrue("123456789012".isPinCode())
    }

    @Test
    fun digitsOverMaxLengthAreNotPinCodes() {
        assertFalse("1234567890123".isPinCode())
    }

    @Test
    fun emptyStringIsNotPinCode() {
        assertFalse("".isPinCode())
    }

    @Test
    fun separatorsAndLettersAreNotPinCodes() {
        assertFalse("12 34".isPinCode())
        assertFalse("12a4".isPinCode())
    }

    @Test
    fun nonAsciiDigitsAreNotPinCodes() {
        assertFalse("١٢٣٤".isPinCode())
    }
}
