package com.artemchep.keyguard.feature.nativeaccount.body

import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pointers, what a path is, and the ids of format 1. */
class PathsAndIdsTest {
    private val fixture = BodyFixture()
    private val layout = fixture.layout

    @Test
    fun `a pointer is read and written with the RFC's two escapes`() {
        assertEquals(listOf("a/b", "c~d", ""), JsonPointer.parse("/a~1b/c~0d/"))
        assertEquals("/a~1b/c~0d", JsonPointer.write(listOf("a/b", "c~d")))
        assertEquals("/~01", JsonPointer.write(listOf("~1")))
        assertEquals(listOf("~1"), JsonPointer.parse("/~01"))
        assertEquals(emptyList(), JsonPointer.parse(""))
        assertNull(JsonPointer.parse("login/password"))
        assertNull(JsonPointer.parse("/a~2"))
        assertNull(JsonPointer.parse("/a~"))
    }

    @Test
    fun `a path is a part an element an order or unknown`() {
        assertEquals(PathKind.Part(listOf("login", "password")), layout.classify("/login/password"))
        assertEquals(PathKind.Part(listOf("identity", "passportNumber")), layout.classify("/identity/passportNumber"))
        val uris = layout.lists.single { it.pointer == "/login/uris" }
        assertEquals(PathKind.Order(uris), layout.classify("/login/uris"))
        assertEquals(PathKind.Element(uris, "x/y"), layout.classify("/login/uris/x~1y"))
        val unknown = listOf(
            "", "/", "/login//uris", "/fields/", "/fields/a/b", "/login",
            "/identity/nickname", "/folderId", "notes", "/a~2",
        )
        unknown.forEach { assertEquals(PathKind.Unknown, layout.classify(it), it) }
        assertEquals(8, layout.lists.size)
        assertEquals(25 + 18 + 10 + 11 + 13, layout.parts.size)

        val view = BodyLayout.view(FormatNames.V1)
        assertEquals(PathKind.Part(listOf("ignoredAlerts", "duplicate")), view.classify("/ignoredAlerts/duplicate"))
        assertEquals(PathKind.Unknown, view.classify("/ignoredAlerts/later"))
        assertIs<PathKind.Part>(view.classify("/favorite"))
        assertEquals(PathKind.Unknown, view.classify("/name"))
        assertIs<PathKind.Part>(BodyLayout.folder(FormatNames.V1).classify("/hierarchyMode"))
    }

    @Test
    fun `a later part is a well-formed unknown path outside lists and parts`() {
        val later = listOf("/identity/nickname", "/spaceship/hull", "/future", "/passport/visa~1stamp")
        later.forEach { assertTrue(layout.isLaterPart(it), it) }
        val not = listOf(
            // Not a pointer, or an empty segment.
            "", "/", "notes", "/a~2", "/login//x", "/spaceship/",
            // Known.
            "/login/password", "/login/uris", "/login/uris/x", "/fields",
            // Inside a list, or above or below a part.
            "/fields/a/b", "/login/uris/x/y", "/copies/x", "/login", "/notes/x",
        )
        not.forEach { assertFalse(layout.isLaterPart(it), it) }
    }

    @Test
    fun `an item's id is a UUID in lower case and back`() {
        val item = Id.of(ByteArray(16) { (it * 17).toByte() })
        val text = ItemIds.text(item)
        assertEquals("00112233-4455-6677-8899-aabbccddeeff", text)
        assertEquals(item, ItemIds.item(text))
        assertEquals(item, ItemIds.item(text.uppercase()))
        assertEquals(text, ItemIds.link(text.uppercase()))
        val notUuids = listOf(
            "00112233445566778899aabbccddeeff",
            "00112233-4455-6677-8899-aabbccddeefg",
            "0011223-34455-6677-8899-aabbccddeeff",
        )
        notUuids.forEach { assertNull(ItemIds.item(it), it) }
        assertEquals("00000000-0000-0000-0000-000000000000", ItemIds.text(ItemIds.CollectionItem))
    }

    @Test
    fun `a drawn id is a UUID of version 7 that starts with its time`() {
        val time = 0x0190_1234_5678uL
        val drawn = fixture.ids.drawn(time)
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(drawn), drawn)
        assertEquals("01901234-5678", drawn.substring(0, 13))
        assertNotEquals(drawn, fixture.ids.drawn(time))
        assertEquals("01901234-5679", fixture.ids.drawn(time + 1u).substring(0, 13))
        assertFailsWith<IllegalArgumentException> { fixture.ids.drawn(1uL shl 48) }
    }

    @Test
    fun `a tag's id comes from its name and its item and a view's from its item`() {
        val tag = fixture.tag("work")
        assertEquals(32, tag.length)
        assertEquals(tag, fixture.ids.tag(fixture.collection, fixture.item, "work"))
        assertNotEquals(tag, fixture.tag("Work"))
        assertNotEquals(tag, fixture.ids.tag(fixture.collection, ItemIds.CollectionItem, "work"))
        val primitives = fixture.codec.primitives
        val data = fixture.collection.toByteArray() + fixture.item.toByteArray() + "work".encodeToByteArray()
        val expected = primitives.hash(Labels.TAG, data)
        assertEquals(expected.copyOf(16).toHexString(), tag)

        val view = fixture.ids.view(fixture.collection, fixture.item)
        val mark = primitives.hash(Labels.MARK, fixture.collection.toByteArray() + fixture.item.toByteArray())
        assertEquals(Id.of(mark.copyOf(16)), view)
    }

    @Test
    fun `an id spelled with digits of another script is no id`() {
        val id = "0123abcd-4567-89ab-cdef-0123456789ab"
        assertEquals(id, ItemIds.item(id)?.let(ItemIds::text))
        assertEquals(id, ItemIds.item(id.uppercase())?.let(ItemIds::text))
        // An Arabic-Indic three and a full-width A each stand for a hex digit, and are none of ASCII.
        assertNull(ItemIds.item(id.replaceFirst('3', '\u0663')))
        assertNull(ItemIds.item(id.replaceFirst('a', '\uFF21')))
        assertNull(ItemIds.item(id.replace('-', '_')))
        assertNull(ItemIds.item(id.dropLast(1)))
    }
}
