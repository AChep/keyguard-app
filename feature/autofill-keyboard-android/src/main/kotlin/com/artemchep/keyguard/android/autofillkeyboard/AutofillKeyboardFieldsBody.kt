package com.artemchep.keyguard.android.autofillkeyboard

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CreditCard
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Pin
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.model.getShapeState
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardField
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.FieldDescriptorKind
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.address1
import com.artemchep.keyguard.res.address2
import com.artemchep.keyguard.res.address3
import com.artemchep.keyguard.res.autofill_keyboard_field_code_digits
import com.artemchep.keyguard.res.back
import com.artemchep.keyguard.res.card_cvv
import com.artemchep.keyguard.res.card_expiry_month
import com.artemchep.keyguard.res.card_expiry_year
import com.artemchep.keyguard.res.card_number
import com.artemchep.keyguard.res.cardholder_name
import com.artemchep.keyguard.res.city
import com.artemchep.keyguard.res.company
import com.artemchep.keyguard.res.country
import com.artemchep.keyguard.res.custom_field
import com.artemchep.keyguard.res.email
import com.artemchep.keyguard.res.expiry_date
import com.artemchep.keyguard.res.identity_first_name
import com.artemchep.keyguard.res.identity_last_name
import com.artemchep.keyguard.res.identity_middle_name
import com.artemchep.keyguard.res.identity_title
import com.artemchep.keyguard.res.one_time_password
import com.artemchep.keyguard.res.password
import com.artemchep.keyguard.res.phone_number
import com.artemchep.keyguard.res.postal_code
import com.artemchep.keyguard.res.state
import com.artemchep.keyguard.res.username
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.theme.combineAlpha
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private val FieldIconSize = 20.dp

/**
 * Dense, so that three rows fit the body with their gaps: 3 × (46 + 2) dp.
 * A touch in a gap still reaches a row, as Compose extends a touch target
 * smaller than 48 dp.
 */
private val FieldRowMinHeight = 46.dp

private val FieldRowGap = 2.dp

/** Leaves the label of a field room next to a long preview. */
private val FieldPreviewMaxWidth = 144.dp

/**
 * The item's fields. Tapping one types it. The context header shows
 * the back key and the item's title, see [FieldsTitle].
 */
@Composable
internal fun FieldsBody(
    state: AutofillKeyboardState.Fields,
    previews: Map<FieldRef, String>,
    totpToken: TotpToken?,
    onKey: (AutofillKeyboardKey) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        itemsIndexed(
            items = state.item.fields,
            // A lazy key must fit in a bundle.
            key = { _, field -> field.ref.lazyKey },
        ) { index, field ->
            FieldRow(
                field = field,
                preview = previews[field.ref],
                totpToken = totpToken,
                shapeState = getShapeState(
                    list = state.item.fields,
                    index = index,
                    predicate = { _, _ -> true },
                ),
                onClick = {
                    onKey(AutofillKeyboardKey.Field(field.ref))
                },
            )
        }
    }
}

/** A back key and the item's title, in place of the context in the header. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun FieldsTitle(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = stringResource(Res.string.back),
            )
        }
        Spacer(
            modifier = Modifier
                .width(4.dp),
        )
        Text(
            modifier = Modifier
                .weight(1f),
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * A field: its icon, its label, and its preview, masked for a secret.
 * The one-time code shows its countdown instead. Never draws a secret.
 */
@Composable
private fun FieldRow(
    field: AutofillKeyboardField,
    preview: String?,
    totpToken: TotpToken?,
    shapeState: Int,
    onClick: () -> Unit,
) {
    val trailing: (@Composable RowScope.() -> Unit)? =
        if (field.kind == FieldDescriptorKind.OneTimeCode && totpToken != null) {
            // lambda
            {
                CodeCountdown(totpToken)
            }
        } else {
            preview?.let {
                // lambda
                {
                    FieldPreview(preview)
                }
            }
        }
    // The row grows past its minimum height with a large font.
    CompositionLocalProvider(
        LocalMinimumInteractiveComponentSize provides FieldRowMinHeight,
    ) {
        FlatItemLayoutExpressive(
            // The first row starts at the top of the body.
            padding = PaddingValues(bottom = FieldRowGap),
            // Lighter than the panel in every theme, as the item cards are.
            backgroundColor = MaterialTheme.colorScheme.surfaceBright,
            shapeState = shapeState,
            contentPadding = PaddingValues(
                horizontal = 16.dp,
                vertical = 4.dp,
            ),
            leadingSpacing = 12.dp,
            rowModifier = Modifier
                .testTag("kb:field:${field.ref.lazyKey}")
                .semantics {
                    role = Role.Button
                },
            leading = {
                Icon(
                    modifier = Modifier
                        .size(FieldIconSize),
                    imageVector = field.kind.icon,
                    contentDescription = null,
                )
            },
            content = {
                Text(
                    text = field.label
                        ?: stringResource(field.kind.label),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailing = trailing,
            onClick = onClick,
        )
    }
}

@Composable
private fun FieldPreview(
    preview: String,
) {
    Text(
        modifier = Modifier
            .widthIn(max = FieldPreviewMaxWidth),
        text = preview,
        style = MaterialTheme.typography.bodySmall,
        color = LocalContentColor.current
            .combineAlpha(MediumEmphasisAlpha),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val FieldRef.lazyKey: String
    get() = when (this) {
        is FieldRef.BuiltIn -> "builtin/${kind.name}"
        is FieldRef.Custom -> "custom/$index"
    }

/** The label of a field of the item's type, as the vault shows it. */
@Suppress("CyclomaticComplexMethod") // One branch per field.
private val FieldDescriptorKind.label: StringResource
    get() = when (this) {
        FieldDescriptorKind.Username -> Res.string.username
        FieldDescriptorKind.Password -> Res.string.password
        FieldDescriptorKind.OneTimeCode -> Res.string.one_time_password
        FieldDescriptorKind.OneTimeCodeDigits -> Res.string.autofill_keyboard_field_code_digits
        FieldDescriptorKind.CardholderName -> Res.string.cardholder_name
        FieldDescriptorKind.CardNumber -> Res.string.card_number
        FieldDescriptorKind.CardExpiryMonth -> Res.string.card_expiry_month
        FieldDescriptorKind.CardExpiryYear -> Res.string.card_expiry_year
        FieldDescriptorKind.CardExpiry -> Res.string.expiry_date
        FieldDescriptorKind.CardSecurityCode -> Res.string.card_cvv
        FieldDescriptorKind.IdentityTitle -> Res.string.identity_title
        FieldDescriptorKind.IdentityFirstName -> Res.string.identity_first_name
        FieldDescriptorKind.IdentityMiddleName -> Res.string.identity_middle_name
        FieldDescriptorKind.IdentityLastName -> Res.string.identity_last_name
        FieldDescriptorKind.IdentityUsername -> Res.string.username
        FieldDescriptorKind.IdentityCompany -> Res.string.company
        FieldDescriptorKind.IdentityEmail -> Res.string.email
        FieldDescriptorKind.IdentityPhone -> Res.string.phone_number
        FieldDescriptorKind.IdentityAddress1 -> Res.string.address1
        FieldDescriptorKind.IdentityAddress2 -> Res.string.address2
        FieldDescriptorKind.IdentityAddress3 -> Res.string.address3
        FieldDescriptorKind.IdentityCity -> Res.string.city
        FieldDescriptorKind.IdentityState -> Res.string.state
        FieldDescriptorKind.IdentityPostalCode -> Res.string.postal_code
        FieldDescriptorKind.IdentityCountry -> Res.string.country
        // A custom field without a name.
        FieldDescriptorKind.Text,
        FieldDescriptorKind.Hidden,
        -> Res.string.custom_field
    }

private val FieldDescriptorKind.icon: ImageVector
    get() = when (this) {
        FieldDescriptorKind.Username,
        FieldDescriptorKind.IdentityUsername,
        -> Icons.Outlined.Person

        FieldDescriptorKind.Password,
        FieldDescriptorKind.CardSecurityCode,
        -> Icons.Outlined.Password

        FieldDescriptorKind.OneTimeCode -> Icons.Outlined.KeyguardTwoFa
        FieldDescriptorKind.OneTimeCodeDigits -> Icons.Outlined.Pin
        FieldDescriptorKind.CardNumber -> Icons.Outlined.CreditCard
        FieldDescriptorKind.CardExpiryMonth,
        FieldDescriptorKind.CardExpiryYear,
        FieldDescriptorKind.CardExpiry,
        -> Icons.Outlined.CalendarMonth

        FieldDescriptorKind.CardholderName,
        FieldDescriptorKind.IdentityTitle,
        FieldDescriptorKind.IdentityFirstName,
        FieldDescriptorKind.IdentityMiddleName,
        FieldDescriptorKind.IdentityLastName,
        -> Icons.Outlined.Badge

        FieldDescriptorKind.IdentityCompany -> Icons.Outlined.Business
        FieldDescriptorKind.IdentityEmail -> Icons.Outlined.Email
        FieldDescriptorKind.IdentityPhone -> Icons.Outlined.Phone
        FieldDescriptorKind.IdentityAddress1,
        FieldDescriptorKind.IdentityAddress2,
        FieldDescriptorKind.IdentityAddress3,
        -> Icons.Outlined.Home

        FieldDescriptorKind.IdentityCity,
        FieldDescriptorKind.IdentityState,
        FieldDescriptorKind.IdentityPostalCode,
        -> Icons.Outlined.LocationOn

        FieldDescriptorKind.IdentityCountry -> Icons.Outlined.Public
        FieldDescriptorKind.Text -> Icons.Outlined.TextFields
        FieldDescriptorKind.Hidden -> Icons.Outlined.VisibilityOff
    }
