package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.AppMode
import com.artemchep.keyguard.android.AutofillActivity
import com.artemchep.keyguard.autofillTarget
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import io.ktor.http.Url
import kotlin.test.Test
import kotlin.test.assertEquals

class AutofillTargetsTest {
    private val login = listOf(AutofillHint.USERNAME, AutofillHint.PASSWORD)

    @Test
    fun `the website uses https unless the scheme says otherwise`() {
        assertEquals(
            listOf(web("https://example.com")),
            autofillTargetOf(null, "example.com", null, login).links,
        )
        assertEquals(
            listOf(web("http://example.com")),
            autofillTargetOf(null, "example.com", "http", login).links,
        )
    }

    @Test
    fun `without a website the target is the app only`() {
        assertEquals(
            listOf(LinkInfoPlatform.Android("com.example.app")),
            autofillTargetOf("com.example.app", null, "https", login).links,
        )
    }

    @Test
    fun `without an app the target is the website only`() {
        assertEquals(
            listOf(web("https://example.com")),
            autofillTargetOf(null, "example.com", "https", login).links,
        )
    }

    @Test
    fun `with both the target is the app and then the website`() {
        assertEquals(
            listOf(
                LinkInfoPlatform.Android("com.android.chrome"),
                web("https://example.com"),
            ),
            autofillTargetOf("com.android.chrome", "example.com", null, login).links,
        )
    }

    @Test
    fun `the hints and the max count pass through`() {
        val target = autofillTargetOf(
            applicationId = "com.example.app",
            webDomain = null,
            webScheme = null,
            hints = listOf(AutofillHint.APP_OTP),
            maxCount = 3,
        )
        assertEquals(listOf(AutofillHint.APP_OTP), target.hints)
        assertEquals(3, target.maxCount)
        assertEquals(
            SUGGESTIONS_MAX_COUNT,
            autofillTargetOf("com.example.app", null, null, login).maxCount,
        )
    }

    @Test
    fun `a structure gives the same target`() {
        val structure = AutofillStructure2(
            applicationId = "com.android.chrome",
            webScheme = "http",
            webDomain = "example.com",
            items = emptyList(),
        )
        assertEquals(
            autofillTargetOf("com.android.chrome", "example.com", "http", emptyList()),
            structure.toAutofillTarget(),
        )
    }

    @Test
    fun `a pick without a structure matches with the hints of its arguments`() {
        assertEquals(login, pick(structure = null, hints = login).autofillTarget?.hints)
        assertEquals(emptyList(), pick(structure = null).autofillTarget?.hints)
    }

    @Test
    fun `a pick with a structure matches with the hints of the structure`() {
        val structure = AutofillStructure2(
            applicationId = "com.example.app",
            items = emptyList(),
        )
        assertEquals(emptyList(), pick(structure = structure, hints = login).autofillTarget?.hints)
    }

    private fun pick(
        structure: AutofillStructure2?,
        hints: List<AutofillHint> = emptyList(),
    ) = AppMode.Pick(
        args = AutofillActivity.Args(
            autofillStructure2 = structure,
            applicationId = "com.example.app",
            hints = hints,
        ),
        onAutofill = { _, _ -> },
    )

    private fun web(url: String) = Url(url).let {
        LinkInfoPlatform.Web(
            url = it,
            frontPageUrl = it,
        )
    }
}
