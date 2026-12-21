package com.artemchep.keyguard.feature.qr

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take

@Composable
fun scanQrScreenState(): ScanQrState = produceScreenState(
    key = "scan_qr",
    initial = ScanQrState(),
) {
    flowOf(createScanQrState())
}

internal fun createScanQrState(): ScanQrState {
    val successEventSink = EventFlow<String>()
    return ScanQrState(
        effects = ScanQrState.SideEffect(
            // A retained tab starts a fresh collection when it becomes visible again.
            onSuccessFlow = successEventSink.take(1),
        ),
        onScan = { barcodes ->
            barcodes.firstNotNullOfOrNull { it.rawValue }?.let(successEventSink::emit)
        },
    )
}
