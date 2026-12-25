package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.feature.nativeaccount.body.BodyLayout
import com.artemchep.keyguard.feature.nativeaccount.body.FormatNames
import com.artemchep.keyguard.provider.nativeaccount.save.NativeValueModel
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The save reads a value as strictly as the protocol does, and writes nothing format 1 does
 * not name.
 */
class NativeValueModelTest {
    private val names = FormatNames.V1.item
    private val layout = BodyLayout.collectionItem(FormatNames.V1)

    @Test
    fun `a bare word is no JSON to the save, at any depth`() {
        listOf("None", "[None]", """{"id":x}""", """{"a":[1,{"b":tru}]}""", "", "{")
            .forEach { text -> assertNull(NativeValueModel.parse(text), text) }
        listOf("[]", """["a","b"]""", """{"id":"x","size":"12"}""", "null", "\"None\"")
            .forEach { text -> assertNotNull(NativeValueModel.parse(text), text) }
    }

    @Test
    fun `a value is written without what format 1 does not name, at every depth`() {
        assertEquals(
            parse("""{"privateKey":"k","bookmarks":[{"url":"ssh://a"}]}"""),
            written("/sshKey", """{"privateKey":"k","extra":1,"bookmarks":[{"url":"ssh://a","extra":2}]}"""),
        )
        // What the part leaves out, which each device works out.
        assertEquals(parse("""{"fingerprint":"f"}"""), written("/gpgKey", """{"fingerprint":"f","metadata":{}}"""))
        // A drawn element's id is never in its value; a tag's name is.
        assertEquals(parse("""{"type":"Text"}"""), written("/fields/x", """{"type":"Text","elementId":"x"}"""))
        assertEquals(parse("""{"name":"work"}"""), written("/tags/x", """{"name":"work","extra":1}"""))
        // A value that is no object, and an order, are written as they stand.
        assertEquals(parse("\"Login\""), written("/type", "\"Login\""))
        assertEquals(parse("""["a","b"]"""), written("/fields", """["a","b"]"""))
        assertNull(NativeValueModel.written(names, layout.classify("/name"), "/name", "None"))
    }

    @Test
    fun `a held value is read without what format 1 does not name`() {
        val kind = layout.classify("/sshKey")
        val held = """{"privateKey":"k","future":1,"bookmarks":[{"url":"ssh://a","future":2}]}"""
        assertEquals(
            parse("""{"privateKey":"k","bookmarks":[{"url":"ssh://a"}]}"""),
            NativeValueModel.reading(names, kind, "/sshKey", held)?.let(::parse),
        )
    }

    @Test
    fun `a value is written over where it is an object of the model`() {
        assertTrue(NativeValueModel.known(layout.classify("/sshKey"), "/sshKey"))
        assertTrue(NativeValueModel.known(layout.classify("/login/uris/x"), "/login/uris"))
        assertFalse(NativeValueModel.known(layout.classify("/name"), "/name"))
        assertFalse(NativeValueModel.known(layout.classify("/login/uris"), "/login/uris"))
    }

    private fun written(
        path: String,
        value: String,
    ) = NativeValueModel.written(names, layout.classify(path), pointerOf(path), value)?.let(::parse)

    private fun pointerOf(path: String): String = when (path) {
        "/fields/x" -> "/fields"
        "/tags/x" -> "/tags"
        else -> path
    }

    private fun parse(text: String) = Json.parseToJsonElement(text)
}
