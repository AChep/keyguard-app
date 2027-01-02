package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.common.model.DKeyguardTransport
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.session.keyguardTransportOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** A live session. Null transport means that its path has not been reported. */
internal data class NativePeerConnection(val transport: DKeyguardTransport?)

/** Only the selected stream's coarse path crosses this boundary. Forwarding never uses ICE. */
internal fun nativePeerConnection(
    kind: TransportKind,
    path: StateFlow<TransportPath?>,
): Flow<NativePeerConnection> = when (kind) {
    TransportKind.RELAY -> flowOf(NativePeerConnection(DKeyguardTransport.RELAY))

    TransportKind.WEBRTC -> path.map { value ->
        NativePeerConnection(value?.let { keyguardTransportOf(kind, it) })
    }
}
