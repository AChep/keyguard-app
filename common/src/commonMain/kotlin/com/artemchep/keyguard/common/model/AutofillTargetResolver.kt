package com.artemchep.keyguard.common.model

import com.artemchep.keyguard.common.util.isBrowserForSuggestions

internal enum class AndroidAppMatchPolicy {
    Disabled,
    ExplicitOnly,
    ExplicitAndFuzzy,
}

/** Resolve before applying account-specific blocks. A blocked website is still a web context. */
private fun androidAppMatchPolicy(
    applicationId: String?,
    hasWebsite: Boolean,
    formKind: AutofillFormKind,
): AndroidAppMatchPolicy = when {
    applicationId == null -> AndroidAppMatchPolicy.Disabled
    isBrowserForSuggestions(applicationId) -> if (!hasWebsite && formKind == AutofillFormKind.Native) {
        AndroidAppMatchPolicy.ExplicitOnly
    } else {
        AndroidAppMatchPolicy.Disabled
    }
    hasWebsite || formKind == AutofillFormKind.Web -> AndroidAppMatchPolicy.ExplicitOnly
    else -> AndroidAppMatchPolicy.ExplicitAndFuzzy
}

internal val AutofillHint.isLoginHint: Boolean
    get() = when (this) {
        AutofillHint.EMAIL_ADDRESS, AutofillHint.PHONE_NUMBER, AutofillHint.USERNAME,
        AutofillHint.PASSWORD, AutofillHint.APP_OTP -> true
        else -> false
    }

/** The original target keeps all its links for block checks, including the browser package. */
internal class ResolvedAutofillTarget(target: AutofillTarget) {
    val username = target.username
    val loginRequested = username != null || target.hints.any { it.isLoginHint }
    val cardRequested = target.hints.any {
        when (it) {
            AutofillHint.CREDIT_CARD_NUMBER, AutofillHint.CREDIT_CARD_EXPIRATION_DATE,
            AutofillHint.CREDIT_CARD_SECURITY_CODE -> true
            else -> false
        }
    }

    // As before, only the first website identifies the request.
    val website = target.links.firstNotNullOfOrNull { it as? LinkInfoPlatform.Web }
    // Package blocks cover the whole request, even when only the website can match logins.
    val requestingApp = target.links.firstNotNullOfOrNull { it as? LinkInfoPlatform.Android }
    val appMatchPolicy = androidAppMatchPolicy(
        applicationId = requestingApp?.packageName,
        hasWebsite = website != null,
        formKind = target.formKind,
    )
    val application = requestingApp.takeUnless { appMatchPolicy == AndroidAppMatchPolicy.Disabled }

    // Card-only requests can use a browser package even when no site was reported.
    val canSuggest = when {
        loginRequested -> website != null || application != null
        cardRequested -> website != null || requestingApp != null
        else -> false
    }
}
