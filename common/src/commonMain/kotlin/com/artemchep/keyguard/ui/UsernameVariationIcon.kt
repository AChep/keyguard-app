package com.artemchep.keyguard.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.UsernameVariation
import com.artemchep.keyguard.common.model.UsernameVariation2
import com.artemchep.keyguard.ui.icons.EmailIcon
import com.artemchep.keyguard.ui.icons.IconBox

val UsernameVariation.icon
    get() = when (this) {
        UsernameVariation.EMAIL -> Icons.Outlined.Email
        UsernameVariation.PHONE -> Icons.Outlined.Call
        UsernameVariation.SSID -> Icons.Outlined.Wifi
        UsernameVariation.USERNAME -> Icons.Outlined.AlternateEmail
    }

val UsernameVariation2.icon
    get() = when (this) {
        is UsernameVariation2.Email -> Icons.Outlined.Email
        is UsernameVariation2.Phone -> Icons.Outlined.Call
        is UsernameVariation2.Username -> Icons.Outlined.AlternateEmail
        is UsernameVariation2.Ssid -> Icons.Outlined.Wifi
    }

@Composable
fun UsernameVariationIcon(
    modifier: Modifier = Modifier,
    usernameVariation: UsernameVariation2,
) {
    when (usernameVariation) {
        is UsernameVariation2.Email -> {
            EmailIcon(
                modifier = modifier
                    .size(24.dp)
                    .clip(CircleShape),
                gravatarUrl = usernameVariation.gravatarUrl,
            )
        }

        else -> {
            val icon = usernameVariation.icon
            IconBox(main = icon)
        }
    }
}
