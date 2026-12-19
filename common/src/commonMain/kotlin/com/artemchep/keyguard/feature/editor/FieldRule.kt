package com.artemchep.keyguard.feature.editor

import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.presentation.editor.ValidationResult
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.StringResource

internal class FieldRule<T>(
    val message: StringResource,
    val severity: ValidationIssue.Severity = ValidationIssue.Severity.Error,
    val invalid: (T) -> Boolean,
)

internal fun requiredText() = FieldRule<String>(Res.string.error_must_not_be_blank) { it.isBlank() }

/** Resolve resources once. A save, including a keyboard shortcut, must validate synchronously. */
internal suspend fun <D> FieldBindings<D>.validator(
    scope: TranslatorScope,
    additional: (D) -> List<ValidationIssue> = { emptyList() },
): (D) -> ValidationResult {
    val checks = fields.flatMap { it.checks(scope) }
    return { input -> ValidationResult(checks.mapNotNull { it(input) } + additional(input)) }
}

private suspend fun <D, T> FieldSpec<D, T>.checks(scope: TranslatorScope): List<(D) -> ValidationIssue?> =
    rules.map { rule ->
        val issue = ValidationIssue(id, scope.translate(label), scope.translate(rule.message), rule.severity)
        val check: (D) -> ValidationIssue? = { input -> issue.takeIf { rule.invalid(read(input)) } }
        check
    }

internal suspend fun <D> FieldSpec<D, String>.validatedText(
    scope: TranslatorScope,
    text: String,
): Validated<String> {
    val error = rules.firstOrNull { it.severity == ValidationIssue.Severity.Error && it.invalid(text) }
    return if (error == null) Validated.Success(text) else Validated.Failure(text, scope.translate(error.message))
}
