package com.artemchep.keyguard.provider.nativeaccount.blob

import kotlinx.io.RawSource
import kotlinx.io.asSource
import kotlinx.io.files.Path
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Paths
import java.nio.file.StandardOpenOption

// Any failure closes the channel before it is thrown on.
@Suppress("TooGenericExceptionCaught")
internal actual fun nativeFileAt(
    path: Path,
    from: Long,
): RawSource {
    val channel = FileChannel.open(Paths.get(path.toString()), StandardOpenOption.READ)
    try {
        channel.position(from)
    } catch (e: Throwable) {
        channel.close()
        throw e
    }
    return Channels.newInputStream(channel).asSource()
}
