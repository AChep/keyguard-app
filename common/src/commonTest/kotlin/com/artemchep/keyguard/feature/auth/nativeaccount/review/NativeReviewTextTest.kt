package com.artemchep.keyguard.feature.auth.nativeaccount.review

import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.attachment
import com.artemchep.keyguard.res.attachments
import com.artemchep.keyguard.res.card_number
import com.artemchep.keyguard.res.unknown
import com.artemchep.keyguard.test.MediumDateFormatter
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class NativeReviewTextTest {
    private val dates = object : DateFormatter by MediumDateFormatter {
        override fun formatDateTimeWithSeconds(instant: Instant) = "formatted ${instant.epochSeconds}"
    }

    private fun preview(
        path: String,
        json: String,
        folders: Map<String, String> = emptyMap(),
    ) = reviewText(
        path = path,
        value = Json.parseToJsonElement(json),
        folders = folders,
        dates = dates,
        join = { first, second -> "$first · $second" },
        label = { it.key },
    )

    @Test
    fun datesAndChoicesUseDisplayValuesWithoutChangingLiteralText() {
        val time = "2025-01-01T00:00:00Z"
        assertEquals("formatted 1735689600", preview("/login/passwordRevisionDate", "\"$time\""))
        assertEquals("formatted 1735689630", preview("/login/passwordRevisionDate", "\"2025-01-01T00:00:30Z\""))
        assertEquals(
            "passkey · formatted 1735689600",
            preview("/login/fido2Credentials/2", """{"creationDate":"$time"}"""),
        )
        assertEquals("yes", preview("/favorite", "true"))
        assertEquals("no", preview("/favorite", "false"))
        assertEquals("none", preview("/reprompt", "\"None\""))
        assertEquals("password", preview("/reprompt", "\"Password\""))
        assertEquals("true", preview("/notes", "\"true\""))
        assertEquals(time, preview("/notes", "\"$time\""))
    }

    @Test
    fun documentDatesKeepFreeTextAndLocalizeCalendarDates() {
        for (type in listOf("passport", "driversLicense")) {
            for (key in listOf("dateOfBirth", "issueDate", "expirationDate")) {
                val path = "/$type/$key"
                assertEquals("medium:2030-01-31", preview(path, "\"2030-01-31\""))
                assertEquals("Jan 2030", preview(path, "\"Jan 2030\""))
            }
        }
    }

    @Test
    fun folderNamesBelongToTheReviewedAccount() {
        val folders = mapOf("work-id" to "Work", "home-id" to "Home")
        assertNull(preview("/folderId", "null", folders))
        assertEquals("Work", preview("/folderId", "\"work-id\"", folders))
        assertEquals("Home", preview("/folderId", "\"home-id\"", folders))
        assertEquals("unknown · 12345678", preview("/folderId", "\"1234567890\"", folders))
    }

    @Test
    fun matchingRulesAndLinkedTargetsDistinguishVersions() {
        fun uri(match: String) = preview("/login/uris/1", """{"uri":"example.org","match":"$match"}""")
        assertEquals("example.org\nuri_match_detection_exact_title", uri("Exact"))
        assertEquals("example.org\nuri_match_detection_never_title", uri("Never"))
        fun field(target: String) = preview("/fields/1", """{"name":"Login","type":"Linked","linkedId":"$target"}""")
        assertEquals("Login · field_type_linked\nusername", field("Login_Username"))
        assertEquals("Login · field_type_linked\npassword", field("Login_Password"))
        val hidden = """{"name":"Site","value":"example.org","type":"Hidden"}"""
        assertEquals("Site · field_type_text_concealed\nexample.org", preview("/fields/1", hidden))
    }

    @Test
    fun labelsDistinguishAnElementFromItsList() {
        assertEquals(Res.string.attachment, reviewFieldLabel("/attachments/1"))
        assertEquals(Res.string.attachments, reviewFieldLabel("/attachments"))
        assertEquals(Res.string.card_number, reviewFieldLabel("/card/number"))
        assertEquals(Res.string.unknown, reviewFieldLabel("/future"))
    }

    @Test
    fun textAndMetadataAreReadableWithoutExposingEncodedKeys() {
        val zeros = "0".repeat(64)
        val file = """{"name":"Notes","size":42,"key":"$zeros","blob":"$zeros"}"""
        val passkey = """{"rpId":"example.org","userName":"Ann","keyValue":"hidden","prfSecret":"hidden"}"""
        assertEquals("Notes", preview("/attachments/1", file))
        assertEquals(
            "passkey · example.org · Ann",
            preview("/login/fido2Credentials/2", passkey),
        )
        assertEquals("Line 1\nLine 2", preview("/notes", """"Line 1\nLine 2""""))
    }

    @Test
    fun keyDetailsAndUnknownObjectsNeverPrintPrivateFields() {
        val keys = """{"fingerprint":"abc","privateKey":"secret","privateKeyArmored":"secret"}"""
        assertEquals("abc", preview("/sshKey", keys))
        assertEquals("abc", preview("/gpgKey", keys))
        assertNull(preview("/gpgKey", """{"privateKeyArmored":"secret"}"""))
        assertNull(preview("/future", keys))
        assertNull(preview("/future", "[$keys]"))
    }

    @Test
    fun structuredFieldsShowTheirValuesWithoutTheStorageFormat() {
        val custom = """{"name":"Site","value":"example.org","type":"Text"}"""
        val url = """{"uri":"https://example.org","uriChecksumBase64":"checksum"}"""
        assertEquals("Site · field_type_text\nexample.org", preview("/fields/1", custom))
        assertEquals("https://example.org\nuri_match_detection_default_title", preview("/login/uris/1", url))
    }
}
