package com.artemchep.keyguard.common.util

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.number

private const val YEAR_DIGITS = 4

// A sortable `yyyyMMddHHmmss` string in the ISO calendar with ASCII digits,
// independently of the user's locale.
fun LocalDateTime.formatDateTimeMachine(): String = buildString {
    append(year.toString().padStart(YEAR_DIGITS, '0'))
    append(month.number.toString().padStart(2, '0'))
    append(day.toString().padStart(2, '0'))
    append(hour.toString().padStart(2, '0'))
    append(minute.toString().padStart(2, '0'))
    append(second.toString().padStart(2, '0'))
}

/**
 * The date of the text in the ISO `YYYY-MM-DD` form, ignoring surrounding
 * whitespace, or `null` if the text is blank or not a valid date.
 */
fun String.toIsoLocalDateOrNull(): LocalDate? {
    val trimmed = trim()
    if (trimmed.isEmpty()) return null
    return LocalDate.Formats.ISO.parseOrNull(trimmed)
}
