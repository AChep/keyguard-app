package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An item's body from the values that show, and back to parts. */
class BodiesTest {
    private val fixture = BodyFixture()
    private val bodies = fixture.bodies

    private fun JsonObject.ids(
        list: String,
        member: String = "elementId",
    ): List<String> = getValue(list).jsonArray.map { it.jsonObject.getValue(member).jsonPrimitive.content }

    @Test
    fun `a list stands in its order with an id named twice skipped an id not there passed over and the rest by id`() {
        val shown = fixture.shown(
            "/fields/d" to """{"name":"D"}""",
            "/fields/b" to """{"name":"B"}""",
            "/fields/c" to """{"name":"C"}""",
            "/fields/a" to """{"name":"A"}""",
            "/fields" to """["c","c","x","a"]""",
        )
        assertEquals(listOf("c", "a", "b", "d"), shown.ids("fields"))
    }

    @Test
    fun `a long explicit order keeps its first occurrences and sorts unnamed elements by UTF-8`() {
        val ids = List(800) { "id-$it" }.reversed()
        val rest = listOf("\uE000", "\uD800\uDC00")
        val shown = (rest.reversed() + ids).associateWith { JsonPrimitive(it) }
        val order = ids + "missing" + ids
        assertEquals((ids + rest).map { JsonPrimitive(it) }, arranged(shown, order).toList())
    }

    @Test
    fun `a list with no order or with one that is not an array of strings stands by id`() {
        val none = fixture.shown("/fields/b" to "{}", "/fields/a" to "{}")
        assertEquals(listOf("a", "b"), none.ids("fields"))
        val notAnOrder = fixture.shown("/fields/b" to "{}", "/fields/a" to "{}", "/fields" to """["b",1]""")
        assertEquals(listOf("a", "b"), notAnOrder.ids("fields"))
    }

    @Test
    fun `an element takes its id from its path and never from what it holds`() {
        val shown = fixture.shown("/attachments/f1" to """{"fileName":"a.txt","id":"other"}""")
        val attachment = shown.getValue("attachments").jsonArray.single().jsonObject
        assertEquals("f1", attachment.getValue("id").jsonPrimitive.content)
        assertEquals("a.txt", attachment.getValue("fileName").jsonPrimitive.content)
    }

    @Test
    fun `a tag shows only at the path its name gives`() {
        val work = fixture.tag("work")
        val shown = fixture.shown(
            "/tags/$work" to """{"name":"work"}""",
            "/tags/0123" to """{"name":"home"}""",
            "/tags/abcd" to """{"title":"home"}""",
        )
        assertEquals(listOf(json("""{"name":"work"}""")), shown.getValue("tags").jsonArray.toList())
    }

    @Test
    fun `a link shows only at the id of the item it points to`() {
        val target = "00112233-4455-6677-8899-AABBCCDDEEFF"
        val shown = fixture.shown(
            "/links/${target.lowercase()}" to """{"remoteCipherId":"$target"}""",
            "/links/$target" to """{"remoteCipherId":"${target.lowercase()}"}""",
        )
        assertEquals(json("""{"remoteCipherId":"$target"}"""), shown.getValue("links").jsonArray.single())
    }

    @Test
    fun `a body whose type says login shows no card part`() {
        val shown = fixture.shown(
            "/type" to "\"Login\"",
            "/login/username" to "\"me\"",
            "/card/number" to "\"4111\"",
            "/name" to "\"Bank\"",
        )
        val expected = json(
            """{"type":"Login","name":"Bank","login":{"username":"me","uris":[],"fido2Credentials":[]},
            |"fields":[],"tags":[],"links":[],"attachments":[],"passwordHistory":[],"copies":[]}
            """.trimMargin(),
        )
        assertEquals(expected, shown)

        val card = fixture.shown("/type" to "\"Card\"", "/login/uris/u1" to "{}", "/card/number" to "\"4111\"")
        assertNull(card["login"])
        assertEquals("4111", card.getValue("card").jsonObject.getValue("number").jsonPrimitive.content)

        val noType = fixture.shown("/login/username" to "\"me\"", "/notes" to "\"n\"")
        assertNull(noType["login"])
        assertEquals("n", noType.getValue("notes").jsonPrimitive.content)
    }

    @Test
    fun `unknown paths and malformed parts leave readable siblings intact`() {
        val shown = fixture.shown(
            "/notes" to "not json",
            "/name" to "\"Bank\"",
            "/somethingNew" to "1",
            "/fields/a" to "[1]",
            "/reprompt" to "null",
        )
        assertEquals("Bank", shown.getValue("name").jsonPrimitive.content)
        assertNull(shown["notes"])
        assertNull(shown["somethingNew"])
        assertNull(shown["reprompt"])
        assertEquals(JsonArray(emptyList()), shown.getValue("fields"))
    }

    @Test
    fun `a new item's body becomes its parts and the parts give the body back`() {
        val body = json(
            """{"type":"Login","name":"Bank","favorite":true,"login":{"username":"me","passwordStrength":{"x":1},
            |"uris":[{"uri":"a","elementId":"u2"},{"uri":"b","elementId":"u1"}],"fido2Credentials":[]},
            |"gpgKey":{"armor":"k","metadata":{"m":1}},"notes":null,
            |"tags":[{"name":"work"},{"name":"home"},{"name":"work"}],"fields":[{"name":"f"}],
            |"links":[],"attachments":[],"passwordHistory":[],"copies":[]}
            """.trimMargin(),
        )
        val parts = bodies.parts(body, fixture.collection, fixture.item, time = 0x0190_0000_0000uL)
        assertEquals(emptySet(), parts.unnamed)
        val byPath = parts.parts.associate { it.path to it.value }
        val work = fixture.tag("work")
        val home = fixture.tag("home")
        val field = byPath.keys.single { it.startsWith("/fields/") }.removePrefix("/fields/")
        assertTrue(field.startsWith("01900000-0000-7"), field)
        // The ids the row's elements hold are not taken: each element's id is drawn.
        val uris = byPath.keys.filter { it.startsWith("/login/uris/") }.map { it.removePrefix("/login/uris/") }
        assertEquals(2, uris.size)
        assertTrue(uris.all { it.startsWith("01900000-0000-7") }, uris.toString())
        val (first, second) = uris.map { id -> id to byPath.getValue("/login/uris/$id") }
            .sortedBy { (_, value) -> value }
            .map { it.first }
        assertEquals(
            setOf(
                "/type", "/name", "/login/username", "/login/uris/$first", "/login/uris/$second", "/login/uris",
                "/gpgKey", "/tags/$work", "/tags/$home", "/tags", "/fields/$field",
            ),
            byPath.keys,
        )
        assertEquals(parts.parts.map { it.path }.sortedWith(Utf8Order), parts.parts.map { it.path })
        assertTrue(sameJson("""["$first","$second"]""", byPath.getValue("/login/uris")))
        assertTrue(sameJson("""[ "$work", "$home" ]""", byPath.getValue("/tags")))
        assertTrue(sameJson("""{"uri":"a"}""", byPath.getValue("/login/uris/$first")))
        assertTrue(sameJson("""{"armor":"k"}""", byPath.getValue("/gpgKey")))

        val shown = bodies.shown(parts.parts, fixture.collection, fixture.item)
        val expected = json(
            """{"type":"Login","name":"Bank","login":{"username":"me",
            |"uris":[{"uri":"a","elementId":"$first"},{"uri":"b","elementId":"$second"}],"fido2Credentials":[]},
            |"tags":[{"name":"work"},{"name":"home"}],"fields":[{"name":"f","elementId":"$field"}],
            |"links":[],"attachments":[],"passwordHistory":[],"copies":[]}
            """.trimMargin(),
        )
        assertTrue(sameJson(expected, shown), shown.keys.toString())
    }

    @Test
    fun `a new item draws an id for every element also two that hold one id`() {
        val held = "01234567-89ab-7cde-8f01-23456789abcd"
        val body = json("""{"fields":[{"name":"a","elementId":"$held"},{"name":"b","elementId":"$held"}]}""")
        val parts = bodies.parts(body, fixture.collection, fixture.item, time = 7uL)
        val elements = parts.parts.filter { it.path.startsWith("/fields/") }
        assertEquals(2, elements.size)
        assertTrue(elements.none { it.path == "/fields/$held" })
        val order = parts.parts.single { it.path == "/fields" }.value
        val drawn = JsonArray(elements.map { JsonPrimitive(it.path.removePrefix("/fields/")) })
        assertTrue(sameJson(drawn.toString(), order))
        assertTrue(sameJson("""{"name":"a"}""", parts.parts.single { it.path == elements.first().path }.value))
    }

    @Test
    fun `an element of the row after whose id the row before lacks is new and gets a drawn id`() {
        val before = json("""{"fields":[{"name":"a","elementId":"e1"}]}""")
        val after = json(
            """{"fields":[{"name":"a","elementId":"e1"},{"name":"b","elementId":"chosen"},
            |{"name":"c","elementId":"twice"},{"name":"d","elementId":"twice"},{"name":"e","elementId":"e1"}]}
            """.trimMargin(),
        )
        val change = bodies.change(before, after, setOf("/fields"), emptySet(), fixture.item, fixture.collection, 5uL)
        val set = change.set.associate { it.path to it.value }
        assertEquals(4, set.size, set.keys.toString())
        assertTrue(set.keys.none { it == "/fields/chosen" || it == "/fields/twice" || it == "/fields/e1" })
        assertTrue(set.keys.all { it.removePrefix("/fields/").startsWith("00000000-0005-7") }, set.keys.toString())
        assertEquals(
            setOf("""{"name":"b"}""", """{"name":"c"}""", """{"name":"d"}""", """{"name":"e"}"""),
            set.values.toSet(),
        )
        assertEquals(emptyList(), change.deleted)
    }

    @Test
    fun `an element that cannot be named is reported and gets no part`() {
        val body = json("""{"tags":[{"title":"x"}],"links":[{"remoteCipherId":"not a uuid"}],"fields":["text"]}""")
        val parts = bodies.parts(body, fixture.collection, fixture.item, time = 1uL)
        assertEquals(setOf("/tags", "/links", "/fields"), parts.unnamed)
        assertEquals(emptyList(), parts.parts)
    }

    @Test
    fun `two bodies give the parts that differ with elements matched by id`() {
        val before = json(
            """{"name":"Bank","notes":"n","login":{"username":"me","password":"p"},
            |"fields":[{"name":"a","value":"1","elementId":"e1"},{"name":"b","elementId":"e2"},
            |{"name":"c","elementId":"e3"}]}
            """.trimMargin(),
        )
        val after = json(
            """{"name":"Bank","login":{"password":"q","username":"me"},
            |"fields":[{"type":"Hidden","value":"9","elementId":"e1"},{"name":"c","elementId":"e3"},
            |{"name":"new"}]}
            """.trimMargin(),
        )
        val scope = setOf("/name", "/notes", "/login/username", "/login/password", "/fields")
        val change = bodies.change(before, after, scope, emptySet(), fixture.item, fixture.collection, time = 5uL)
        val set = change.set.associate { it.path to it.value }
        val drawn = set.keys.single { it.startsWith("/fields/") && it != "/fields/e1" }
        assertEquals(setOf("/login/password", "/fields/e1", drawn), set.keys)
        assertTrue(sameJson("""{"type":"Hidden","value":"9"}""", set.getValue("/fields/e1")))
        assertTrue(sameJson("""{"name":"new"}""", set.getValue(drawn)))
        assertEquals(listOf("/fields/e2", "/notes"), change.deleted)

        val narrow = bodies.change(before, after, setOf("/name"), emptySet(), fixture.item, fixture.collection, 5uL)
        assertEquals(emptyList(), narrow.set)
        assertEquals(emptyList(), narrow.deleted)
    }

    @Test
    fun `an order is written only for a list the user put in order`() {
        val before = json("""{"fields":[{"name":"a","elementId":"e1"},{"name":"b","elementId":"e2"}]}""")
        val after = json("""{"fields":[{"name":"b","elementId":"e2"},{"name":"a","elementId":"e1"}]}""")
        val fields = setOf("/fields")
        val unordered = bodies.change(before, after, fields, emptySet(), fixture.item, fixture.collection, 5uL)
        assertEquals(emptyList(), unordered.set)
        val ordered = bodies.change(before, after, emptySet(), fields, fixture.item, fixture.collection, 5uL)
        assertEquals(listOf("/fields"), ordered.set.map { it.path })
        assertTrue(sameJson("""["e2","e1"]""", ordered.set.single().value))
    }

    @Test
    fun `the same tag added twice is one element`() {
        val before = json("""{"tags":[]}""")
        val after = json("""{"tags":[{"name":"work"},{"name":"work"}]}""")
        val change = bodies.change(before, after, setOf("/tags"), emptySet(), fixture.item, fixture.collection, 5uL)
        assertEquals(listOf("/tags/${fixture.tag("work")}"), change.set.map { it.path })
    }

    @Test
    fun `a value is written over the one it replaces and keeps what this build does not know`() {
        // At the top: a member this build does not know stays, a known one the writer removed goes.
        val held = """{"uri":"a","match":"Host","fromLater":{"x":1}}"""
        val read = """{"uri":"a","match":"Host"}"""
        val made = """{"uri":"b"}"""
        val written = writeOver(held, read, made)
        assertTrue(sameJson("""{"uri":"b","fromLater":{"x":1}}""", written), written)
        assertEquals(made, writeOver(null, read, made))
        assertEquals(made, writeOver("not json", read, made))
        assertEquals(made, writeOver("\"text\"", read, made))
        assertEquals(made, writeOver(held, null, made))
    }

    @Test
    fun `a member this build does not know stays inside a nested object`() {
        val held = """{"name":"k","key":{"alg":"ed25519","fromLater":true}}"""
        val read = """{"name":"k","key":{"alg":"ed25519"}}"""
        val made = """{"name":"renamed","key":{"alg":"ed25519"}}"""
        val written = writeOver(held, read, made)
        assertTrue(sameJson("""{"name":"renamed","key":{"alg":"ed25519","fromLater":true}}""", written), written)
        // A known member inside the nested object that the writer changed is the writer's.
        val changed = writeOver(held, read, """{"name":"k","key":{"alg":"rsa"}}""")
        assertTrue(sameJson("""{"name":"k","key":{"alg":"rsa","fromLater":true}}""", changed), changed)
    }

    @Test
    fun `a member this build does not know stays inside an element of an array the writer did not change`() {
        val held = """{"name":"k","bookmarks":[{"url":"a","fromLater":1},{"url":"b"}]}"""
        val read = """{"name":"k","bookmarks":[{"url":"a"},{"url":"b"}]}"""
        val made = """{"name":"renamed","bookmarks":[{"url":"a"},{"url":"b"}]}"""
        val written = writeOver(held, read, made)
        assertTrue(
            sameJson("""{"name":"renamed","bookmarks":[{"url":"a","fromLater":1},{"url":"b"}]}""", written),
            written,
        )
        // An array the writer changed is the writer's.
        val changed = writeOver(held, read, """{"name":"k","bookmarks":[{"url":"b"}]}""")
        assertTrue(sameJson("""{"name":"k","bookmarks":[{"url":"b"}]}""", changed), changed)
    }

    private val sshKey = FormatNames.V1.item.parts.getValue("/sshKey").shape
    private val uri = FormatNames.V1.item.element("/login/uris")

    @Test
    fun `a bookmark keeps what this build does not know when the writer edits another bookmark`() {
        val held = """{"bookmarks":[{"url":"a","fromLater":1},{"url":"b","fromLater":2}]}"""
        val read = """{"bookmarks":[{"url":"a"},{"url":"b"}]}"""
        val made = """{"bookmarks":[{"url":"a"},{"name":"B","url":"b"},{"url":"c"}]}"""
        val written = writeOver(held, read, made, sshKey)
        assertTrue(
            sameJson(
                """{"bookmarks":[{"url":"a","fromLater":1},{"name":"B","url":"b","fromLater":2},{"url":"c"}]}""",
                written,
            ),
            written,
        )
    }

    @Test
    fun `a bookmark keeps what this build does not know when the writer puts the bookmarks in another order`() {
        val held = """{"bookmarks":[{"url":"a","fromLater":1},{"url":"b"},{"url":"c","fromLater":3}]}"""
        val read = """{"bookmarks":[{"url":"a"},{"url":"b"},{"url":"c"}]}"""
        // c and a swap places, b is taken out.
        val made = """{"bookmarks":[{"url":"c"},{"url":"a"}]}"""
        val written = writeOver(held, read, made, sshKey)
        assertTrue(
            sameJson("""{"bookmarks":[{"url":"c","fromLater":3},{"url":"a","fromLater":1}]}""", written),
            written,
        )
    }

    @Test
    fun `a bookmark whose url the writer changed is a new one and loses what this build does not know`() {
        val held = """{"bookmarks":[{"url":"a","fromLater":1},{"url":"b","fromLater":2}]}"""
        val read = """{"bookmarks":[{"url":"a"},{"url":"b"}]}"""
        val made = """{"bookmarks":[{"url":"a2"},{"url":"b"}]}"""
        val written = writeOver(held, read, made, sshKey)
        assertTrue(sameJson("""{"bookmarks":[{"url":"a2"},{"url":"b","fromLater":2}]}""", written), written)
    }

    @Test
    fun `bookmarks with the same url are matched exactly first and then in their order`() {
        val held = """{"bookmarks":[{"name":"x","url":"a","n":1},{"name":"y","url":"a","n":2},{"url":"a","n":3}]}"""
        val read = """{"bookmarks":[{"name":"x","url":"a"},{"name":"y","url":"a"},{"url":"a"}]}"""
        // The second is the held second as it is; the first and the third match by url, in order.
        val made = """{"bookmarks":[{"name":"z","url":"a"},{"name":"y","url":"a"},{"name":"w","url":"a"}]}"""
        val written = writeOver(held, read, made, sshKey)
        assertTrue(
            sameJson(
                """{"bookmarks":[{"name":"z","url":"a","n":1},{"name":"y","url":"a","n":2},""" +
                    """{"name":"w","url":"a","n":3}]}""",
                written,
            ),
            written,
        )
    }

    @Test
    fun `a signature is matched by its fingerprint`() {
        val held = """{"uri":"a","signatures":[{"certFingerprintSha256":"f1","fromLater":1},""" +
            """{"certFingerprintSha256":"f2","fromLater":2}]}"""
        val read = """{"uri":"a","signatures":[{"certFingerprintSha256":"f1"},{"certFingerprintSha256":"f2"}]}"""
        val made = """{"uri":"b","signatures":[{"certFingerprintSha256":"f2"},{"certFingerprintSha256":"f3"}]}"""
        val written = writeOver(held, read, made, uri)
        assertTrue(
            sameJson(
                """{"uri":"b","signatures":[{"certFingerprintSha256":"f2","fromLater":2},""" +
                    """{"certFingerprintSha256":"f3"}]}""",
                written,
            ),
            written,
        )
    }

    @Test
    fun `an array held and read with different sizes is the writer's`() {
        val held = """{"bookmarks":[{"url":"a","fromLater":1},{"url":"b"}]}"""
        // This build could not read the second bookmark, so the two do not line up.
        val read = """{"bookmarks":[{"url":"a"}]}"""
        val made = """{"bookmarks":[{"url":"a"},{"url":"c"}]}"""
        val written = writeOver(held, read, made, sshKey)
        assertTrue(sameJson(made, written), written)
    }

    @Test
    fun `an array of text has no key and is the writer's`() {
        val shape = FormatNames.V1.item.parts.getValue("/movedFrom").shape
        val held = """{"collection":"c","item":"i","seen":["a","b"],"fromLater":1}"""
        val read = """{"collection":"c","item":"i","seen":["a","b"]}"""
        val made = """{"collection":"c","item":"i","seen":["b","c"]}"""
        val written = writeOver(held, read, made, shape)
        assertTrue(sameJson("""{"collection":"c","item":"i","seen":["b","c"],"fromLater":1}""", written), written)
    }

    @Test
    fun `with no shape the writer supplies the entire array`() {
        val held = """{"bookmarks":[{"url":"a","fromLater":1},{"url":"b"}]}"""
        val read = """{"bookmarks":[{"url":"a"},{"url":"b"}]}"""
        val made = """{"bookmarks":[{"url":"a"},{"name":"B","url":"b"}]}"""
        assertTrue(sameJson(made, writeOver(held, read, made)))
        // With the shape, the first bookmark keeps what this build does not know.
        val keyed = writeOver(held, read, made, sshKey)
        assertTrue(sameJson("""{"bookmarks":[{"url":"a","fromLater":1},{"name":"B","url":"b"}]}""", keyed), keyed)
    }

    @Test
    fun `a value the writer did not change stays as it is held`() {
        val held = """{"uri":"a","fromLater":{"x":1}}"""
        assertEquals(held, writeOver(held, """{"uri":"a"}""", """{"uri":"a"}"""))
    }

    @Test
    fun `a known member the writer removed goes at every depth`() {
        val held = """{"name":"k","key":{"alg":"ed25519","bits":256,"fromLater":true},"note":"n"}"""
        val read = """{"name":"k","key":{"alg":"ed25519","bits":256},"note":"n"}"""
        val made = """{"name":"k","key":{"alg":"ed25519"}}"""
        val written = writeOver(held, read, made)
        assertTrue(sameJson("""{"name":"k","key":{"alg":"ed25519","fromLater":true}}""", written), written)
    }

    @Test
    fun `a user's order keeps the ids the row does not show in their places`() {
        val held = HeldOrder.Ids(listOf("a", "h", "b", "c", "a"))
        val there = setOf("a", "b", "c", "h", "z")
        // The row shows a, b and c; h and z are there and not shown. The user puts c first. As it
        // stood the order was a h b c z: h goes back after a, and z after c.
        assertTrue(sameJson("""["c","z","a","h","b"]""", userOrder(held, there, listOf("c", "a", "b"))))
        val first = HeldOrder.Ids(listOf("h", "a", "b"))
        assertTrue(sameJson("""["h","b","a"]""", userOrder(first, setOf("a", "b", "h"), listOf("b", "a"))))
        assertTrue(sameJson("""["b","a"]""", userOrder(HeldOrder.NotReceived, setOf("a", "b", "h"), listOf("b", "a"))))
        assertTrue(sameJson("""["b","h","a"]""", userOrder(HeldOrder.None, setOf("a", "b", "h"), listOf("b", "a"))))
    }

    @Test
    fun `editing keeps consecutive missing ids with their preceding visible id`() {
        val held = HeldOrder.Ids(listOf("absent", "a", "x", "y", "a", "b"))
        val edited = userOrder(held, setOf("a", "b", "z"), listOf("b", "b", "a"))
        assertTrue(sameJson("""["absent","b","z","a","x","y"]""", edited), edited)
    }

    @Test
    fun `two values are compared as JSON and not as text`() {
        assertTrue(sameJson("""{"a":1,"b":[true,"x"]}""", """{ "b":[true,"x"], "a":1.0 }"""))
        assertTrue(sameJson("1e2", "100"))
        assertFalse(sameJson("""["a","b"]""", """["b","a"]"""))
        assertFalse(sameJson("\"1\"", "1"))
        assertFalse(sameJson("null", "\"null\""))
        assertTrue(sameJson("not json", "not json"))
    }
}
