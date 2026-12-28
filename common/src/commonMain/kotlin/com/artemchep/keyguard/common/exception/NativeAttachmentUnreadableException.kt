package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.provider.nativeaccount.blob.NATIVE_FILE_MAX_BYTES
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.io.IOException

/**
 * An attachment of a native account does not open: its blob is not on the device, a piece of
 * it does not check under its file key, or it ends early or goes on after its last piece. The
 * message names no file.
 */
class NativeAttachmentUnreadableException :
    IOException("The attachment's blob does not open."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_attachment_unreadable)
}

/**
 * A file picked for an attachment of a native account cannot be opened or read to be sealed.
 * The platform's own error may hold the file's address, and so its name: this one names
 * nothing, and carries no cause.
 */
class NativeFileUnreadableException :
    IOException("The file to attach cannot be read."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_file_unreadable)
}

/**
 * An attachment of a native account cannot be opened here: its blob is on another device of
 * the account, and none that holds it could be reached in time. The
 * message names no file.
 */
class NativeAttachmentElsewhereException :
    IOException("The attachment's blob is not on this device."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_attachment_elsewhere)
}

/**
 * An item of a native account cannot be copied here: a copy seals each file again, and a file of
 * the item is on another device of the account only. The message names no
 * file.
 */
class NativeCopyFileElsewhereException :
    IOException("A blob of the item is not on this device."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_copy_file_elsewhere)
}

/** A file without a reliable size at pick time exceeded the limit while streaming. */
class NativeFileTooLargeException :
    IOException("The file exceeds the native attachment limit."),
    Readable,
    NoAnalytics {
    override val title: TextHolder
        get() = TextHolder.Formatted(
            format = Res.string.error_file_must_be_n_or_smaller,
            argument = TextHolder.Value(humanReadableByteCountSI(NATIVE_FILE_MAX_BYTES)),
        )
}
