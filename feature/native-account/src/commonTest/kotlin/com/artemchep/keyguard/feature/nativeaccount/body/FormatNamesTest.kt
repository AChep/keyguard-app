package com.artemchep.keyguard.feature.nativeaccount.body

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Format 1's names, and what [conform] does with a value. */
class FormatNamesTest {
    private val item = FormatNames.V1.item

    @Test
    fun `format 1 cuts a body into the parts the format lists`() {
        assertEquals(25 + 18 + 10 + 11 + 13, item.parts.size)
        assertEquals(
            setOf(
                "/fields",
                "/tags",
                "/links",
                "/attachments",
                "/passwordHistory",
                "/copies",
                "/login/uris",
                "/login/fido2Credentials",
            ),
            item.lists.keys,
        )
        assertEquals(Shape.Enum(item.kinds.keys), item.parts.getValue("/type").shape)
        assertEquals(10, item.kinds.size)
        assertEquals(69, (item.parts.getValue("/customIcon").shape as Shape.Enum).values.size)
        val view = FormatNames.V1.view.parts.keys
        assertEquals(2 + 17, view.size)
        assertTrue("/ignoredAlerts/duplicate_uris" in view)
        assertEquals(listOf("/name", "/parentId", "/hierarchyMode"), FormatNames.V1.folder.parts.keys.toList())
        assertEquals(JsonPrimitive("Path"), FormatNames.V1.folder.parts.getValue("/hierarchyMode").default)
    }

    @Test
    fun `a layout from format 1 has the parts and lists of the format's tables`() {
        val layout = BodyLayout.collectionItem(FormatNames.V1)
        val identity = listOf(
            "title", "firstName", "middleName", "lastName", "address1", "address2", "address3", "city", "state",
            "postalCode", "country", "company", "email", "phone", "ssn", "username", "passportNumber", "licenseNumber",
        )
        val bankAccount = listOf(
            "bankName", "nameOnAccount", "accountType", "accountNumber", "routingNumber", "branchNumber", "pin",
            "swiftCode", "iban", "bankContactPhone",
        )
        val driversLicense = listOf(
            "firstName", "middleName", "lastName", "dateOfBirth", "licenseNumber", "issuingCountry", "issuingState",
            "issueDate", "expirationDate", "issuingAuthority", "licenseClass",
        )
        val passport = listOf(
            "surname", "givenName", "dateOfBirth", "sex", "birthPlace", "nationality", "issuingCountry",
            "passportNumber", "passportType", "nationalIdentificationNumber", "issuingAuthority", "issueDate",
            "expirationDate",
        )
        val parts = listOf(
            "/type", "/name", "/notes", "/reprompt", "/customIcon", "/iconImage",
            "/login/username", "/login/password", "/login/passwordRevisionDate", "/login/totp",
            "/card/cardholderName", "/card/brand", "/card/number", "/card/expMonth", "/card/expYear", "/card/code",
            "/environment", "/secureNote", "/sshKey", "/gpgKey",
            "/createdDate", "/deletedDate", "/archivedDate", "/expiredDate", "/movedFrom",
        ) + identity.map { "/identity/$it" } +
            bankAccount.map { "/bankAccount/$it" } +
            driversLicense.map { "/driversLicense/$it" } +
            passport.map { "/passport/$it" }
        assertEquals(parts.map { checkNotNull(JsonPointer.parse(it)) }.toSet(), layout.parts.toSet())
        val drawn = listOf("/fields", "/passwordHistory", "/copies", "/login/uris", "/login/fido2Credentials")
            .map { ListLayout(checkNotNull(JsonPointer.parse(it)), ElementIds.Drawn, "elementId") }
        val lists = drawn + listOf(
            ListLayout(listOf("attachments"), ElementIds.Drawn, "id"),
            ListLayout(listOf("tags"), ElementIds.Tag, "name"),
            ListLayout(listOf("links"), ElementIds.Link, "remoteCipherId"),
        )
        assertEquals(lists.toSet(), layout.lists.toSet())
        val kindObjects = setOf(
            "login", "card", "identity", "secureNote", "sshKey", "bankAccount", "driversLicense", "passport",
            "gpgKey", "environment",
        )
        assertEquals(kindObjects, layout.kindObjects)
        assertEquals(mapOf(listOf("gpgKey") to setOf("metadata")), layout.leftOut)

        val view = BodyLayout.view(FormatNames.V1).parts.toSet()
        assertEquals(2 + 17, view.size)
        assertTrue(listOf("favorite") in view && listOf("ignoredAlerts", "duplicate_uris") in view)
        assertEquals(
            setOf(listOf("name"), listOf("parentId"), listOf("hierarchyMode")),
            BodyLayout.folder(FormatNames.V1).parts.toSet(),
        )
        assertEquals(setOf(listOf("accountIcon")), BodyLayout.account(FormatNames.V1).parts.toSet())
    }

    @Test
    fun `conform takes out the members a value's shape lacks at every depth`() {
        val sshKey = json(
            """{"privateKey":"k","agent":true,
            |"bookmarks":[{"url":"ssh://a","port":22},{"name":"b","url":"ssh://b"}]}
            """.trimMargin(),
        )
        val conformed = conform(item.parts.getValue("/sshKey").shape, sshKey)
        assertEquals(
            json("""{"privateKey":"k","bookmarks":[{"url":"ssh://a"},{"name":"b","url":"ssh://b"}]}"""),
            conformed.value,
        )
        assertEquals(emptyList(), conformed.notInFormat)

        val uri = json(
            """{"uri":"https://a","match":"Host","later":1,"signatures":[{"certFingerprintSha256":"ab","by":"x"}]}""",
        )
        val conformedUri = conform(assertNotNull(item.element("/login/uris")), uri)
        assertEquals(
            json("""{"uri":"https://a","match":"Host","signatures":[{"certFingerprintSha256":"ab"}]}"""),
            conformedUri.value,
        )

        val image = json("""{"png":"pixels","reference":{"accountId":"local","uuid":"entry"}}""")
        assertEquals(json("""{"png":"pixels"}"""), conform(item.parts.getValue("/iconImage").shape, image).value)

        val gpgKey = conform(item.parts.getValue("/gpgKey").shape, json("""{"fingerprint":"f","metadata":{"a":1}}"""))
        assertEquals(json("""{"fingerprint":"f"}"""), gpgKey.value)
    }

    @Test
    fun `conform over a whole body takes out what the format does not name`() {
        val body = json(
            """{"type":"Login","name":"n","spaceship":{"number":"1"},"login":{"username":"u","uris":[],
            |"passwordStrength":{"password":"p"}},"fields":[{"type":"Text","value":"v","elementId":"e"}]}
            """.trimMargin(),
        )
        val conformed = conform(item.shape, body)
        assertEquals(
            json(
                """{"type":"Login","name":"n","login":{"username":"u","uris":[]},
                |"fields":[{"type":"Text","value":"v"}]}
                """.trimMargin(),
            ),
            conformed.value,
        )
    }

    @Test
    fun `conform reports enum values and kinds the format does not list and keeps them`() {
        val kind = conform(item.parts.getValue("/type").shape, JsonPrimitive("Spaceship"))
        assertEquals(listOf(""), kind.notInFormat)
        assertEquals(JsonPrimitive("Spaceship"), kind.value)
        assertEquals(emptyList(), conform(item.parts.getValue("/type").shape, JsonPrimitive("SshKey")).notInFormat)

        val field = json("""{"type":"Linked","linkedId":"Card_Pin","name":"pin"}""")
        val conformed = conform(assertNotNull(item.element("/fields")), field)
        assertEquals(listOf("/linkedId"), conformed.notInFormat)
        assertEquals(field, conformed.value)

        val body = json("""{"type":"Spaceship","customIcon":"Rocket","reprompt":1,"secureNote":{"type":"Markdown"}}""")
        assertEquals(
            listOf("/type", "/customIcon", "/reprompt", "/secureNote/type"),
            conform(item.shape, body).notInFormat,
        )
        // Null is no name: whether a member may be null is the reader's to say.
        assertEquals(emptyList(), conform(item.parts.getValue("/customIcon").shape, JsonNull).notInFormat)
    }

    @Test
    fun `conform leaves what is not of the shape's kind as it is`() {
        val notAnObject = JsonPrimitive("text")
        assertEquals(
            Conformed(notAnObject, emptyList()),
            conform(item.parts.getValue("/sshKey").shape, notAnObject),
        )
        val anything = json("""{"a":{"b":[1]}}""")
        assertEquals(Conformed(anything, emptyList()), conform(Shape.Opaque, anything))
    }

    @Test
    fun `names that do not fit together are refused`() {
        assertFailsWith<IllegalArgumentException> {
            Member(Shape.Text, required = true, nullable = true, default = JsonNull)
        }
        assertFailsWith<IllegalArgumentException> {
            BodyNames(item.shape, item.split, item.naming - "/copies", item.kinds, item.leftOut)
        }
        assertFailsWith<IllegalArgumentException> {
            BodyNames(item.shape, item.split, item.naming, item.kinds + ("Spaceship" to "spaceship"), item.leftOut)
        }
    }
}
