package com.artemchep.keyguard.android.autofill

import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.LinkInfoPlatform
import io.ktor.http.Url

/** The most items autofill suggests for a single target. */
const val SUGGESTIONS_MAX_COUNT = 10

/**
 * The target that autofill matches the items against: the app, and
 * the website if one is known. The website uses `https` unless the
 * [webScheme] says otherwise.
 */
fun autofillTargetOf(
    applicationId: String?,
    webDomain: String?,
    webScheme: String?,
    hints: List<AutofillHint>,
    maxCount: Int = SUGGESTIONS_MAX_COUNT,
): AutofillTarget = AutofillTarget(
    links = listOfNotNull(
        // application id
        applicationId?.let {
            LinkInfoPlatform.Android(
                packageName = it,
            )
        },
        // website
        webDomain?.let {
            val schema = webScheme ?: "https"
            val url = Url("$schema://$it")
            LinkInfoPlatform.Web(
                url = url,
                frontPageUrl = url,
            )
        },
    ),
    hints = hints,
    maxCount = maxCount,
)

fun AutofillStructure2.toAutofillTarget(): AutofillTarget = autofillTargetOf(
    applicationId = applicationId,
    webDomain = webDomain,
    webScheme = webScheme,
    hints = items.map { it.hint },
)
