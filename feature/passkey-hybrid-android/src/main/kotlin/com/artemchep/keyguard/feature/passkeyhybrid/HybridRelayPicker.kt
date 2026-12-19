package com.artemchep.keyguard.feature.passkeyhybrid

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.PasskeyRelayServer
import com.artemchep.keyguard.feature.home.settings.KgPicker
import com.artemchep.keyguard.feature.home.settings.LocalSettingPaneComponents
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.cancel
import com.artemchep.keyguard.res.custom
import com.artemchep.keyguard.res.passkey_hybrid_relay_apple
import com.artemchep.keyguard.res.passkey_hybrid_relay_custom_help
import com.artemchep.keyguard.res.passkey_hybrid_relay_custom_title
import com.artemchep.keyguard.res.passkey_hybrid_relay_custom_value
import com.artemchep.keyguard.res.passkey_hybrid_relay_domain_hint
import com.artemchep.keyguard.res.passkey_hybrid_relay_domain_id
import com.artemchep.keyguard.res.passkey_hybrid_relay_experimental
import com.artemchep.keyguard.res.passkey_hybrid_relay_google
import com.artemchep.keyguard.res.passkey_hybrid_relay_hostname
import com.artemchep.keyguard.res.passkey_hybrid_relay_keyguard
import com.artemchep.keyguard.res.passkey_hybrid_relay_privacy
import com.artemchep.keyguard.res.passkey_hybrid_relay_title
import com.artemchep.keyguard.res.save
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.util.fidohybrid.HybridRelay
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun HybridRelayPicker(relay: State<HybridRelaySelection?>) {
    val selection = relay.value ?: return
    val server = selection.server
    val google = stringResource(Res.string.passkey_hybrid_relay_google)
    val keyguard = stringResource(Res.string.passkey_hybrid_relay_keyguard)
    val apple = stringResource(Res.string.passkey_hybrid_relay_apple)
    val experimentalApple = stringResource(Res.string.passkey_hybrid_relay_experimental, apple)
    val label = when (server) {
        PasskeyRelayServer.Google -> google
        PasskeyRelayServer.KEYGUARD -> keyguard
        PasskeyRelayServer.Apple -> experimentalApple
        is PasskeyRelayServer.Custom ->
            stringResource(Res.string.passkey_hybrid_relay_custom_value, server.domainId.toString())
    }
    val custom = (server as? PasskeyRelayServer.Custom)?.takeUnless { it == PasskeyRelayServer.KEYGUARD }
    var editing by rememberSaveable { mutableStateOf(false) }

    fun preset(provider: PasskeyRelayServer, title: String) = FlatItemAction(
        title = TextHolder.Value(title),
        selected = server == provider,
        onClick = { selection.onSelect(provider) },
    )

    LocalSettingPaneComponents.current.KgPicker(
        title = stringResource(Res.string.passkey_hybrid_relay_title),
        text = label,
        dropdown = listOf(
            preset(PasskeyRelayServer.Google, google),
            preset(PasskeyRelayServer.KEYGUARD, keyguard),
            preset(PasskeyRelayServer.Apple, experimentalApple),
            FlatItemAction(
                title = TextHolder.Value(stringResource(Res.string.custom)),
                selected = custom != null,
                onClick = { editing = true },
            ),
        ),
    )
    HybridFootnote(text = stringResource(Res.string.passkey_hybrid_relay_privacy))
    if (editing) {
        CustomRelayDialog(
            current = custom,
            onDismiss = { editing = false },
            onSave = {
                selection.onSelect(it)
                editing = false
            },
        )
    }
}

@Composable
private fun CustomRelayDialog(
    current: PasskeyRelayServer.Custom?,
    onDismiss: () -> Unit,
    onSave: (PasskeyRelayServer.Custom) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf(current?.domainId?.toString().orEmpty()) }
    val custom = remember(input) { PasskeyRelayServer.parseCustom(input) }
    val host = remember(custom) { custom?.let { HybridRelay(it.domainId).host } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.passkey_hybrid_relay_custom_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(Res.string.passkey_hybrid_relay_custom_help))
                OutlinedTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = input,
                    onValueChange = { input = it },
                    label = { Text(stringResource(Res.string.passkey_hybrid_relay_domain_id)) },
                    supportingText = { Text(stringResource(Res.string.passkey_hybrid_relay_domain_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = input.isNotEmpty() && custom == null,
                    singleLine = true,
                )
                if (host != null) {
                    Column {
                        Text(
                            text = stringResource(Res.string.passkey_hybrid_relay_hostname),
                            style = MaterialTheme.typography.labelMedium,
                        )
                        Text(host, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = custom != null, onClick = { custom?.let(onSave) }) {
                Text(stringResource(Res.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
