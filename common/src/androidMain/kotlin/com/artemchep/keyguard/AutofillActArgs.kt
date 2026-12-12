package com.artemchep.keyguard

import com.artemchep.keyguard.android.AutofillActivity
import com.artemchep.keyguard.android.AutofillSaveActivity
import com.artemchep.keyguard.android.autofill.autofillTargetOf
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.AutofillTarget
import com.artemchep.keyguard.common.model.GeneratorContext
import com.artemchep.keyguard.feature.home.vault.add.AddRoute
import com.artemchep.keyguard.feature.home.vault.add.of

actual typealias AutofillActArgs = AutofillActivity.Args

actual typealias AutofillSaveActArgs = AutofillSaveActivity.Args

actual val AppMode.autofillTarget: AutofillTarget?
    get() = when (this) {
        // Activity targets have always matched sites over HTTPS. A reported
        // scheme is still evidence of a web form when the host is missing.
        is AppMode.Pick -> autofillTargetOf(
            applicationId = args.applicationId,
            webDomain = args.webDomain,
            webScheme = args.webScheme?.let { "https" },
            maxCount = -1,
            hints = args.autofillStructure2?.items?.map { it.hint } ?: args.hints,
            formKind = args.autofillStructure2?.formKind ?: args.formKind,
        )

        is AppMode.Save -> autofillTargetOf(
            applicationId = args.applicationId,
            webDomain = args.webDomain,
            webScheme = args.webScheme?.let { "https" },
            maxCount = -1,
            hints = args.autofillStructure2?.items?.map { it.hint }.orEmpty(),
            formKind = args.autofillStructure2?.formKind ?: AutofillFormKind.Unknown,
        )

        is AppMode.Main ->
            null

        is AppMode.QuickSearch ->
            null

        is AppMode.PickPasskey ->
            null

        is AppMode.SavePasskey -> rpId?.let {
            autofillTargetOf(
                applicationId = null,
                webDomain = it.removePrefix("https://"),
                webScheme = "https",
                maxCount = -1,
                hints = listOf(AutofillHint.EMAIL_ADDRESS),
            )
        }

        is AppMode.SavePassword -> id?.let {
            AutofillTarget(
                username = it,
                hints = listOf(AutofillHint.EMAIL_ADDRESS),
            )
        }
    }

actual val AppMode.generatorTarget: GeneratorContext
    get() = when (this) {
        is AppMode.Pick -> {
            val host = args.webDomain
            GeneratorContext(
                host = host,
            )
        }

        is AppMode.Save -> {
            val host = args.webDomain
            GeneratorContext(
                host = host,
            )
        }

        is AppMode.Main -> {
            GeneratorContext(
                host = null,
            )
        }

        is AppMode.QuickSearch -> {
            GeneratorContext(
                host = null,
            )
        }

        is AppMode.PickPasskey -> {
            GeneratorContext(
                host = null,
            )
        }

        is AppMode.SavePasskey -> {
            val host = rpId
            GeneratorContext(
                host = host,
            )
        }

        is AppMode.SavePassword -> {
            GeneratorContext(
                host = null,
            )
        }
    }

actual fun AddRoute.Args.Autofill.Companion.leof(
    source: AutofillActArgs,
): AddRoute.Args.Autofill = of(source)

actual fun AddRoute.Args.Autofill.Companion.leof(
    source: AutofillSaveActArgs,
): AddRoute.Args.Autofill = of(source)
