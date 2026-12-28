package com.artemchep.keyguard.feature.auth.nativeaccount.people

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import com.artemchep.keyguard.common.model.generateAccentColors
import com.artemchep.keyguard.feature.home.vault.component.rememberSecretAccentColor
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.keyguardsync.devices.KeyguardAvatarStack
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.ui.Avatar
import com.artemchep.keyguard.ui.theme.combineAlpha

/** What a person's avatar shows: their [initials], on an accent drawn from [accentSeed], their id. */
@Immutable
data class NativePersonAvatar(
    val initials: String,
    val accentSeed: String,
)

/** The avatar of [person], whom a screen calls [name]: as an account's avatar is made of its name. */
internal fun nativePersonAvatar(
    person: NativePerson,
    name: String,
) = NativePersonAvatar(
    initials = VaultItemIcon.TextIcon.short(name).text,
    accentSeed = person.id.toString(),
)

/** The accent of the avatar of the person whose avatar has [accentSeed], as account avatars draw theirs. */
@Composable
private fun rememberNativePersonAccent(accentSeed: String): Color {
    val colors = remember(accentSeed) {
        generateAccentColors(accentSeed)
    }
    return rememberSecretAccentColor(
        accentLight = colors.light,
        accentDark = colors.dark,
    )
}

@Composable
private fun personAvatarColor(seed: String): Color = MaterialTheme.colorScheme.background
    .combineAlpha(AVATAR_TINT_ALPHA)
    .compositeOver(rememberNativePersonAccent(seed))

/** The name next to the avatar already identifies the person to screen readers. */
@Composable
internal fun NativePersonAvatarIcon(
    initials: String,
    accentSeed: String,
    active: Boolean,
) {
    Avatar(
        modifier = Modifier.clearAndSetSemantics { },
        color = if (active) personAvatarColor(accentSeed) else MaterialTheme.colorScheme.surfaceVariant,
        shape = CircleShape,
    ) {
        Text(
            text = initials,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/** The [avatars] of people as a stack for a slot of a row, or [large] for a header, see [KeyguardAvatarStack]. */
@Composable
internal fun NativePeopleStack(
    avatars: List<NativePersonAvatar>,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    KeyguardAvatarStack(
        modifier = modifier,
        count = avatars.size,
        connected = false,
        avatarColor = { index -> personAvatarColor(avatars[index].accentSeed) },
        large = large,
    ) { index ->
        Text(
            text = avatars[index].initials,
            style = if (large) MaterialTheme.typography.labelLarge else MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private const val AVATAR_TINT_ALPHA = 0.25f
