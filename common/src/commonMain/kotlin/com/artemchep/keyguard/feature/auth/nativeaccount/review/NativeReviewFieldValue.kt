package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_conflicts_deleted
import com.artemchep.keyguard.res.native_excluded_unavailable
import com.artemchep.keyguard.res.native_review_no_preview
import com.artemchep.keyguard.res.native_value_not_received
import com.artemchep.keyguard.res.native_value_unavailable
import com.artemchep.keyguard.ui.theme.monoFontFamily
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun NativeReviewFieldValue(
    path: String,
    deleted: Boolean,
    json: String?,
    folders: Map<String, String>,
    dates: DateFormatter,
    copy: Boolean,
    missing: Boolean = false,
) {
    val text = when {
        deleted -> stringResource(Res.string.native_conflicts_deleted)

        json == null && copy -> stringResource(Res.string.native_excluded_unavailable)

        json == null && missing -> stringResource(Res.string.native_value_not_received)

        json == null -> stringResource(Res.string.native_value_unavailable)

        else -> {
            val value = remember(json) { Json.parseToJsonElement(json) }
            reviewText(
                path = path,
                value = value,
                folders = folders,
                dates = dates,
                join = { first, second -> stringResource(Res.string.generic_detail_pair, first, second) },
                label = { stringResource(it) },
            )
                ?.ifEmpty { stringResource(Res.string.empty_value) }
                ?: stringResource(Res.string.native_review_no_preview)
        }
    }
    SelectionContainer {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge.withContentDirection(),
            fontFamily = if (path == "/login/password" && json != null && !deleted) monoFontFamily else null,
            color = if (deleted || json == null) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
}
