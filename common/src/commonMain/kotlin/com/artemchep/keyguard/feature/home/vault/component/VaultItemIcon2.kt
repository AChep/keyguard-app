package com.artemchep.keyguard.feature.home.vault.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.artemchep.keyguard.feature.entryicon.EntryImageView
import com.artemchep.keyguard.feature.entryicon.rememberEntryImageBitmap
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultItemPresentation
import com.artemchep.keyguard.ui.AvatarBadgeIcon
import com.artemchep.keyguard.ui.AvatarBuilder
import com.artemchep.keyguard.ui.icons.FaviconIcon
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.KeyguardFavourite
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.painterResource

private fun Modifier.vaultImage() = fillMaxSize()
    .padding(3.dp)
    .clip(CircleShape)

/** The content of the `Avatar` of a vault item: a picture, a symbol or its initials. */
@Composable
fun BoxScope.VaultItemIcon2(
    icon: VaultItemIcon,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
) {
    when (icon) {
        is VaultItemIcon.CustomImage -> {
            val bitmap = rememberEntryImageBitmap(icon.png)
            if (bitmap != null) {
                EntryImageView(
                    bitmap = bitmap,
                    modifier = modifier.vaultImage(),
                )
            } else {
                VaultItemIcon2(
                    icon = icon.fallback,
                    modifier = modifier,
                    color = color,
                )
            }
        }

        is VaultItemIcon.VectorIcon -> {
            Icon(
                modifier = modifier
                    .align(Alignment.Center),
                imageVector = icon.imageVector,
                contentDescription = null,
                tint = color,
            )
        }

        is VaultItemIcon.TextIcon -> {
            val circleColor = Color.White
                .combineAlpha(0.1f)
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(circleColor),
            ) {
                Text(
                    modifier = Modifier
                        .align(Alignment.Center),
                    text = icon.text,
                    textAlign = TextAlign.Center,
                    color = color,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        is VaultItemIcon.ImageIcon -> {
            Image(
                modifier = modifier.vaultImage(),
                painter = painterResource(icon.imageRes),
                contentDescription = null,
            )
        }

        is VaultItemIcon.WebsiteIcon,
        is VaultItemIcon.AppIcon,
        -> {
            val fallback = when (icon) {
                is VaultItemIcon.WebsiteIcon -> icon.fallback
                is VaultItemIcon.AppIcon -> icon.fallback
            }
            var failed by remember(icon) {
                mutableStateOf(false)
            }
            if (failed && fallback != null) {
                VaultItemIcon2(
                    icon = fallback,
                    modifier = modifier,
                    color = color,
                )
            } else {
                FaviconIcon(
                    modifier = modifier.vaultImage(),
                    imageModel = {
                        when (icon) {
                            is VaultItemIcon.WebsiteIcon -> icon.data
                            is VaultItemIcon.AppIcon -> icon.data
                        }
                    },
                    onError = if (fallback != null) {
                        {
                            failed = true
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
fun AccountListItemTextIcon(
    modifier: Modifier = Modifier,
    item: VaultItemPresentation,
) = AccountListItemTextIcon(
    modifier = modifier,
    icon = item.icon,
    accentLight = item.accentLight,
    accentDark = item.accentDark,
    active = item.source.service.remote != null,
    favorite = item.favourite,
    reprompt = item.source.reprompt,
    attachments = item.attachments,
)

/**
 * The avatar of an item, with the badges of the vault list.
 *
 * @param active The item belongs to a synced account.
 */
@Composable
fun AccountListItemTextIcon(
    icon: VaultItemIcon,
    accentLight: Color,
    accentDark: Color,
    active: Boolean,
    favorite: Boolean,
    reprompt: Boolean,
    attachments: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = rememberSecretAccentColor(
        accentLight = accentLight,
        accentDark = accentDark,
    )
    AvatarBuilder(
        modifier = modifier,
        icon = icon,
        accent = accent,
        active = active,
        badge = {
            if (favorite) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.KeyguardFavourite,
                )
            }
            if (reprompt) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.Lock,
                )
            }
            if (attachments) {
                AvatarBadgeIcon(
                    imageVector = Icons.Outlined.KeyguardAttachment,
                )
            }
        },
    )
}
