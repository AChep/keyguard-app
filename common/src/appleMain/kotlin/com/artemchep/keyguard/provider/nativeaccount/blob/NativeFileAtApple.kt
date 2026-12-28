package com.artemchep.keyguard.provider.nativeaccount.blob

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSource
import kotlinx.io.files.Path
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.errno
import platform.posix.lseek
import platform.posix.open

/** The bytes read from the file at once. */
private const val READ_BYTES = 65_536L

@OptIn(ExperimentalForeignApi::class)
internal actual fun nativeFileAt(
    path: Path,
    from: Long,
): RawSource {
    val fd = open(path.toString(), O_RDONLY or O_CLOEXEC)
    // The platform's error may hold the file's address: it is not passed on.
    if (fd < 0) throw IOException("The file does not open.")
    if (lseek(fd, from.convert(), SEEK_SET) < 0) {
        close(fd)
        throw IOException("The file does not open at its offset.")
    }
    return FileAtSource(fd)
}

/** A file descriptor read from where it stands. */
@OptIn(ExperimentalForeignApi::class)
private class FileAtSource(private val fd: Int) : RawSource {
    private var closed = false

    @Suppress("ReturnCount") // Nothing asked, bytes read, or the end of the file.
    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        check(!closed) { "The file is closed." }
        if (byteCount == 0L) return 0L
        val bytes = ByteArray(minOf(byteCount, READ_BYTES).toInt())
        while (true) {
            val n = bytes.usePinned { pinned -> platform.posix.read(fd, pinned.addressOf(0), bytes.size.convert()) }
                .toLong()
            when {
                n > 0 -> {
                    sink.write(bytes, 0, n.toInt())
                    return n
                }

                n == 0L -> return -1L

                errno == EINTR -> continue

                else -> throw IOException("The file does not read.")
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        platform.posix.close(fd)
    }
}
