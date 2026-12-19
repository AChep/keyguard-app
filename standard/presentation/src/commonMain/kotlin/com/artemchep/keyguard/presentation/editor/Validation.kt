package com.artemchep.keyguard.presentation.editor

/** A localized description of a rule failure. Keep input values out of labels and messages. */
data class ValidationIssue(
    val fieldId: String?,
    val label: String,
    val message: String,
    val severity: Severity = Severity.Error,
) {
    enum class Severity { Error, Warning }
}

data class ValidationResult(val issues: List<ValidationIssue> = emptyList()) {
    val errors = issues.filter { it.severity == ValidationIssue.Severity.Error }
    val hasErrors get() = errors.isNotEmpty()

    fun error(fieldId: String) = errors.firstOrNull { it.fieldId == fieldId }?.message
}

/** Controls how the UI responds to errors. Neither policy permits an invalid write. */
enum class ValidationPolicy {
    DisableSave,
    ShowErrorsOnSubmit,
}
