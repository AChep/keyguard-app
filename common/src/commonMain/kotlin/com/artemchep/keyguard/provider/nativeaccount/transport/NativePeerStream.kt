package com.artemchep.keyguard.provider.nativeaccount.transport

import com.artemchep.keyguard.common.io.closeQuietly
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.feature.p2psync.transport.TransportKind
import com.artemchep.keyguard.feature.p2psync.transport.TransportPath
import com.artemchep.keyguard.provider.keyguard.transport.IceServersGrant
import kotlinx.coroutines.flow.StateFlow

/**
 * A Noise stream to one peer device, see [NativePeerConnector]: each message is one Noise
 * transport message. The stream closes at the end of input or when [NativePeerConnector.join] ends.
 */
class NativePeerStream internal constructor(
    private val inner: ByteStream,
    /** The handshake hash, 32 bytes, equal on both sides. */
    val handshakeHash: ByteArray,
    /** The peer's static X25519 key, as the handshake learnt it. */
    val remoteStatic: ByteArray,
    /** The transport the stream runs on. */
    val kind: TransportKind,
    /** The path the stream's own connection settled on, `null` before it did or where none is known. */
    val path: StateFlow<TransportPath?>,
    /**
     * The ICE servers this side gave the connection, if any: a connection relayed through
     * TURN lasts only as long as their credentials, see [IceServersGrant.msUntilRefresh].
     */
    val iceServers: IceServersGrant?,
) : ByteStream by inner {
    override suspend fun read(): ByteArray? = inner.read() ?: run {
        // The end of the stream all the same, also where it fails to close.
        closeQuietly { close() }
        null
    }

    override fun toString(): String = "NativePeerStream($kind)"
}
