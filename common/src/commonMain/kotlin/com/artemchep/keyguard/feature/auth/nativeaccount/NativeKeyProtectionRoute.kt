package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fingerprint
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.MasterKdf
import com.artemchep.keyguard.feature.dialog.Dialog
import com.artemchep.keyguard.feature.home.vault.component.FlatItemTextContent2
import com.artemchep.keyguard.feature.navigation.DialogRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.close
import com.artemchep.keyguard.res.masterkdf_argon2id
import com.artemchep.keyguard.res.masterkdf_iterations_label
import com.artemchep.keyguard.res.masterkdf_memory_label
import com.artemchep.keyguard.res.masterkdf_parallelism_label
import com.artemchep.keyguard.res.masterkdf_summary_iterations_plural
import com.artemchep.keyguard.res.masterkdf_summary_parallelism_plural
import com.artemchep.keyguard.res.masterkdf_title
import com.artemchep.keyguard.res.native_approve_biometric
import com.artemchep.keyguard.res.native_approve_disable
import com.artemchep.keyguard.res.native_approve_disable_all
import com.artemchep.keyguard.res.native_approve_methods
import com.artemchep.keyguard.res.native_key_protection_approval
import com.artemchep.keyguard.res.native_key_protection_derived
import com.artemchep.keyguard.res.native_key_protection_hardware
import com.artemchep.keyguard.res.native_key_protection_signing_key
import com.artemchep.keyguard.res.native_key_protection_title
import com.artemchep.keyguard.res.native_password_repair
import com.artemchep.keyguard.ui.FlatItemLayout
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The protection in use on this device. The wrapping key and the wrapped seed stay out of the route. */
internal data class NativeKeyProtectionRoute(
    val accountId: String,
    val hardwareBacked: Boolean,
    val memoryKib: Int,
    val passes: Int,
    val lanes: Int,
) : DialogRoute {
    @Composable
    override fun Content() {
        val controller = LocalNavigationController.current
        val actions = produceProtectionActions(accountId)
        Dialog(
            icon = icon(Icons.Outlined.Shield),
            title = { Text(stringResource(Res.string.native_key_protection_title)) },
            contentScrollable = true,
            content = {
                Column {
                    ProtectionDetail(
                        Icons.Outlined.Key,
                        Res.string.native_key_protection_signing_key,
                        stringResource(
                            if (hardwareBacked) {
                                Res.string.native_key_protection_hardware
                            } else {
                                Res.string.native_key_protection_derived
                            },
                        ),
                    )
                    ProtectionDetail(
                        Icons.Outlined.Security,
                        Res.string.masterkdf_title,
                        stringResource(Res.string.masterkdf_argon2id),
                    )
                    ProtectionDetail(
                        Icons.Outlined.Memory,
                        Res.string.masterkdf_memory_label,
                        (memoryKib / MasterKdf.Argon2id.KIB_PER_MIB).toString(),
                    )
                    ProtectionDetail(
                        Icons.Outlined.Repeat,
                        Res.string.masterkdf_iterations_label,
                        pluralStringResource(Res.plurals.masterkdf_summary_iterations_plural, passes, passes),
                    )
                    ProtectionDetail(
                        Icons.Outlined.Layers,
                        Res.string.masterkdf_parallelism_label,
                        pluralStringResource(Res.plurals.masterkdf_summary_parallelism_plural, lanes, lanes),
                    )
                    if (actions?.biometric == true) {
                        ProtectionDetail(
                            Icons.Outlined.Fingerprint,
                            Res.string.native_key_protection_approval,
                            stringResource(Res.string.native_approve_methods),
                        )
                    }
                    if (actions != null) ProtectionButtons(actions)
                }
            },
            actions = {
                TextButton(onClick = { controller.queue(NavigationIntent.Pop) }) {
                    Text(stringResource(Res.string.close))
                }
            },
        )
    }
}

@Composable
private fun ProtectionButtons(actions: NativeProtectionActions) {
    actions.notice?.let { notice ->
        Text(
            modifier = Modifier.padding(horizontal = Dimens.horizontalPadding, vertical = 8.dp),
            text = notice,
        )
    }
    Column(modifier = Modifier.padding(horizontal = 4.dp)) {
        actions.repair?.let {
            TextButton(onClick = it) { Text(stringResource(Res.string.native_password_repair)) }
        }
        actions.enable?.let {
            TextButton(onClick = it) { Text(stringResource(Res.string.native_approve_biometric)) }
        }
        actions.disable?.let {
            TextButton(onClick = it) { Text(stringResource(Res.string.native_approve_disable)) }
        }
        actions.disableAll?.let {
            TextButton(onClick = it) { Text(stringResource(Res.string.native_approve_disable_all)) }
        }
    }
}

@Composable
private fun ProtectionDetail(
    icon: ImageVector,
    title: StringResource,
    value: String,
) {
    FlatItemLayout(
        leading = { Icon(icon, contentDescription = null) },
        content = {
            FlatItemTextContent2(
                title = { Text(stringResource(title)) },
                text = { Text(value) },
            )
        },
        enabled = true,
    )
}
