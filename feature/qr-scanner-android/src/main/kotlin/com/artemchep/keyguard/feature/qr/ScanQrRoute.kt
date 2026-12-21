package com.artemchep.keyguard.feature.qr

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.artemchep.keyguard.feature.navigation.RouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.platform.util.isRelease
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.retry
import com.artemchep.keyguard.res.scanqr_unsupported_error
import com.google.mlkit.vision.barcode.common.Barcode
import org.jetbrains.compose.resources.stringResource

object ScanQrRoute : RouteForResult<String> {
    @Composable
    override fun Content(
        transmitter: RouteResultTransmitter<String>,
    ) {
        ScanQrScreen(
            transmitter = transmitter,
        )
    }
}

object ScanQrRouteFactoryAndroid : ScanQrRouteFactory {
    override fun create(): RouteForResult<String> = ScanQrRoute

    override fun createVault(passkeys: Boolean): RouteForResult<VaultQrScan> = VaultCameraRoute(passkeys)
}

private class VaultCameraRoute(passkeys: Boolean) : RouteForResult<VaultQrScan> {
    private val capabilities = VaultQrCapabilities(webSharing = !isRelease, passkeys = passkeys)

    @Composable
    override fun Content(transmitter: RouteResultTransmitter<VaultQrScan>) {
        var invalid by remember { mutableStateOf(false) }
        var done by remember { mutableStateOf(false) }
        fun read(raw: String, live: Boolean) {
            if (done || invalid) return
            val scan = VaultQrScan.read(raw, live, capabilities)
            if (scan.pending) {
                done = true
                transmitter.invoke(scan)
            } else {
                invalid = true
            }
        }

        val state = ScanQrState { codes ->
            codes.singleOrNull { it.format == Barcode.FORMAT_QR_CODE }?.rawValue?.let { read(it, true) }
        }
        val load = produceLoadQrStateWithEffects { read(it, false) }
        ScanQrScreen(state, load?.onSelectFile, capabilities)
        if (invalid) {
            AlertDialog(
                onDismissRequest = { invalid = false },
                text = { Text(stringResource(Res.string.scanqr_unsupported_error)) },
                confirmButton = {
                    TextButton(onClick = { invalid = false }) { Text(stringResource(Res.string.retry)) }
                },
            )
        }
    }
}
