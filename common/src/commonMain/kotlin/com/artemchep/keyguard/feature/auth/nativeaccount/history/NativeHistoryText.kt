package com.artemchep.keyguard.feature.auth.nativeaccount.history

import com.artemchep.keyguard.feature.auth.nativeaccount.review.reviewFieldLabel
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.provider.nativeaccount.save.NativeHistoryFields
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.folder
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.generic_name
import com.artemchep.keyguard.res.native_history_changed
import com.artemchep.keyguard.res.native_history_created
import com.artemchep.keyguard.res.native_history_favorite
import com.artemchep.keyguard.res.native_history_link
import com.artemchep.keyguard.res.native_history_location
import com.artemchep.keyguard.res.native_history_more_changes_plural
import com.artemchep.keyguard.res.native_history_other
import com.artemchep.keyguard.res.native_history_removed
import com.artemchep.keyguard.res.native_history_type
import com.artemchep.keyguard.res.notes
import com.artemchep.keyguard.res.one_time_password_authenticator_key
import com.artemchep.keyguard.res.password
import com.artemchep.keyguard.res.passwordhistory_header_title
import com.artemchep.keyguard.res.unknown
import com.artemchep.keyguard.res.username
import org.jetbrains.compose.resources.StringResource

/** Prefer the most recognizable fields in the two-field preview. */
private val primaryFields = setOf(
    Res.string.generic_name,
    Res.string.password,
    Res.string.username,
    Res.string.notes,
    Res.string.one_time_password_authenticator_key,
    Res.string.native_history_favorite,
    Res.string.folder,
    Res.string.native_history_link,
    Res.string.passwordhistory_header_title,
)

private fun historyFieldLabel(path: String): StringResource = when (path) {
    "/favorite" -> Res.string.native_history_favorite
    "/links" -> Res.string.native_history_link
    "/createdDate" -> Res.string.native_history_created
    "/movedFrom" -> Res.string.native_history_location
    "/type" -> Res.string.native_history_type
    else -> reviewFieldLabel(path)
}

private data class Change(
    val action: StringResource?,
    val field: StringResource,
)

internal class NativeHistoryText(
    val summary: String,
    val details: List<String>,
)

internal suspend fun TranslatorScope.nativeHistoryText(fields: NativeHistoryFields): NativeHistoryText {
    fun changes(
        paths: Set<String>,
        action: StringResource,
    ) = paths.map { path ->
        val name = historyFieldLabel(path)
        if (name == Res.string.unknown) Change(null, Res.string.native_history_other) else Change(action, name)
    }
    val changes = (
        changes(fields.changed, Res.string.native_history_changed) +
            changes(fields.removed, Res.string.native_history_removed)
        )
        .distinct()
        .sortedBy { it.field !in primaryFields }

    // Keep field names standalone so their grammatical case does not depend on the action.
    suspend fun describe(
        change: Change,
        second: StringResource? = null,
    ): String {
        val first = translate(change.field)
        val action = change.action ?: return first
        val names = if (second == null) {
            first
        } else {
            listOf(first, translate(second)).joinToString(translate(Res.string.generic_list_separator))
        }
        return translate(Res.string.generic_detail_pair, translate(action), names)
    }

    val first = changes.firstOrNull()
    val second = changes.getOrNull(1)
    val label = when {
        first == null -> translate(Res.string.native_history_other)
        second == null -> describe(first)
        first.action == second.action -> describe(first, second.field)
        else -> listOf(describe(first), describe(second)).joinToString("\n")
    }
    val details = changes.drop(2).map { describe(it) }
    val summary = if (details.isEmpty()) {
        label
    } else {
        val more = translate(Res.plurals.native_history_more_changes_plural, details.size, details.size)
        // Keep a leading count with its phrase when the fields and the fallback text run in opposite directions.
        translate(Res.string.generic_detail_pair, label, "\u2068$more\u2069")
    }
    return NativeHistoryText(summary, details)
}
