package com.artemchep.keyguard.feature.auth.nativeaccount.review

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.withContentDirection
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardDeviceBadge
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAlternative
import com.artemchep.keyguard.provider.nativeaccount.save.NativeConflict
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.native_conflicts_author
import com.artemchep.keyguard.res.native_conflicts_confirm
import com.artemchep.keyguard.res.native_conflicts_confirm_deletion
import com.artemchep.keyguard.res.native_conflicts_current
import com.artemchep.keyguard.res.native_conflicts_other
import com.artemchep.keyguard.res.native_conflicts_use
import com.artemchep.keyguard.res.native_device_label
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_person_unnamed
import com.artemchep.keyguard.res.unknown
import org.jetbrains.compose.resources.stringResource

internal class NativeReviewChoice(
    val field: NativeConflict,
    val version: NativeAlternative,
)

@Composable
internal fun ReviewConfirmation(
    choice: NativeReviewChoice,
    state: NativeReviewState.Conflicts,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(reviewFieldLabel(choice.field.path)), maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            ReviewConfirmationContent(choice.version, state, current = choice.version.entry == choice.field.winner)
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                state.resolve?.invoke(choice.field, choice.version.entry)
            }) { Text(stringResource(Res.string.native_conflicts_use)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
        },
    )
}

@Composable
internal fun ReviewConfirmationContent(
    version: NativeAlternative,
    state: NativeReviewState.Conflicts,
    current: Boolean,
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ReviewVersionHeading(version, state, current)
        val confirmation = if (version.deleted) {
            Res.string.native_conflicts_confirm_deletion
        } else {
            Res.string.native_conflicts_confirm
        }
        Text(stringResource(confirmation), style = LocalTextStyle.current.withContentDirection())
    }
}

@Composable
internal fun ReviewVersionHeading(
    version: NativeAlternative,
    state: NativeReviewState.Conflicts,
    current: Boolean,
) {
    val person = state.people[version.author]
    val author = when {
        person?.isOwn == true -> stringResource(Res.string.native_people_you)
        person != null -> state.names[person.id] ?: person.name ?: stringResource(Res.string.native_person_unnamed)
        else -> version.author?.let(::shortId) ?: stringResource(Res.string.unknown)
    }
    val device = person?.devices?.firstOrNull { it.id == version.device }?.label
        ?: stringResource(Res.string.native_device_label, shortId(version.device))
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (person != null) {
            val avatar = nativePersonAvatar(person, person.name ?: author)
            NativePersonAvatarIcon(avatar.initials, avatar.accentSeed, person.active)
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (current) {
                KeyguardDeviceBadge(text = stringResource(Res.string.native_conflicts_current))
            } else {
                Text(stringResource(Res.string.native_conflicts_other), style = MaterialTheme.typography.labelMedium)
            }
            val time = state.dates.formatDateTime(version.time)
            Text(
                text = stringResource(Res.string.native_conflicts_author, author, device, time),
                style = MaterialTheme.typography.bodySmall.withContentDirection(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
