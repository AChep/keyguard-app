package com.artemchep.keyguard.provider.nativeaccount.blob

import kotlinx.io.RawSource
import kotlinx.io.files.Path

/**
 * The file [path] opened for reading at byte [from], by the platform's positional read: nothing
 * before [from] is read. A peer that asks for a range far into a blob costs one open.
 *
 * @throws kotlinx.io.IOException where it does not open.
 */
internal expect fun nativeFileAt(
    path: Path,
    from: Long,
): RawSource
