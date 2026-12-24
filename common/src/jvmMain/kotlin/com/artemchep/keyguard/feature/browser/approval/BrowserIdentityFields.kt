package com.artemchep.keyguard.feature.browser.approval

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.browser.BrowserOperation
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityField
import com.artemchep.keyguard.feature.browserextension.protocol.BrowserIdentityMode
import com.artemchep.keyguard.res.*
import org.jetbrains.compose.resources.stringResource

/** Never display page-supplied labels in an approval. */
@Composable
internal fun BrowserIdentityFields(operation: BrowserOperation.FillIdentity) {
    val section = when (operation.mode) {
        BrowserIdentityMode.SHIPPING -> Res.string.browser_extension_approval_identity_shipping
        BrowserIdentityMode.BILLING -> Res.string.browser_extension_approval_identity_billing
        null -> Res.string.browser_extension_approval_identity_fields
    }
    val labels = operation.fields.map { stringResource(it.label()) }
    Spacer(modifier = Modifier.height(8.dp))
    BrowserApprovalNote(stringResource(section))
    BrowserApprovalNote(labels.distinct().joinToString())
}

@Suppress("CyclomaticComplexMethod") // Exhaustive mapping of the supported enum entries.
private fun BrowserIdentityField.label() = when (this) {
    BrowserIdentityField.HONORIFIC_PREFIX -> Res.string.identity_title
    BrowserIdentityField.GIVEN_NAME -> Res.string.identity_first_name
    BrowserIdentityField.ADDITIONAL_NAME -> Res.string.identity_middle_name
    BrowserIdentityField.FAMILY_NAME -> Res.string.identity_last_name
    BrowserIdentityField.NAME -> Res.string.identity_full_name
    BrowserIdentityField.ORGANIZATION -> Res.string.company
    BrowserIdentityField.EMAIL -> Res.string.email
    BrowserIdentityField.TEL -> Res.string.phone
    BrowserIdentityField.STREET_ADDRESS -> Res.string.address
    BrowserIdentityField.ADDRESS_LINE1 -> Res.string.address1
    BrowserIdentityField.ADDRESS_LINE2 -> Res.string.address2
    BrowserIdentityField.ADDRESS_LINE3 -> Res.string.address3
    BrowserIdentityField.ADDRESS_LEVEL2 -> Res.string.city
    BrowserIdentityField.ADDRESS_LEVEL1 -> Res.string.state
    BrowserIdentityField.POSTAL_CODE -> Res.string.postal_code
    BrowserIdentityField.COUNTRY -> Res.string.country
    BrowserIdentityField.COUNTRY_NAME -> Res.string.country
}
