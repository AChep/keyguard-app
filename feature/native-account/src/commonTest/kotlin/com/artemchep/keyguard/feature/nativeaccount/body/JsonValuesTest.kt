package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A value is read as JSON strictly: a bare word is no JSON, whatever the library makes of it. */
class JsonValuesTest {
    private val fixture = BodyFixture()

    @Test
    fun `a literal that is not JSON's is refused at any depth`() {
        listOf("None", "tru", "01", "+1", ".5", "1.", "NaN", "Infinity", """{"a":None}""", """[1,[2,{"b":x}]]""")
            .forEach { text -> assertNull(parseJson(text), text) }
        listOf("true", "false", "null", "0", "-0.5", "1e5", "2E-3", "\"None\"", """{"a":[1,true,null,"x"]}""")
            .forEach { text -> assertNotNull(parseJson(text), text) }
    }

    @Test
    fun `a bare word is omitted from the body`() {
        val shown = fixture.shown("/type" to "\"Login\"", "/name" to "\"Bank\"", "/reprompt" to "None")
        assertNull(shown["reprompt"])
        assertEquals(JsonPrimitive("Bank"), shown["name"])
    }

    @Test
    fun `strings are compared as text and never as numbers`() {
        assertFalse(sameJson("\"1\"", "1"))
        assertFalse(sameJson("\"1.0\"", "\"1\""))
        assertTrue(sameJson("1.0", "1"))
        // Text that is not JSON equals only the same text.
        assertTrue(sameJson("None", "None"))
        assertFalse(sameJson("None", "\"None\""))
    }
}
