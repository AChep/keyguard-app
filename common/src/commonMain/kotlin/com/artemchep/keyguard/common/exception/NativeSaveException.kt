package com.artemchep.keyguard.common.exception

import com.artemchep.keyguard.common.model.NoAnalytics
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res

/**
 * Why a command wrote nothing to a native account: its save was handed
 * back or refused. The message holds no value of the item.
 */
sealed class NativeSaveException(message: String) :
    IllegalStateException(message),
    Readable,
    NoAnalytics

/** The row was written since its writer read it, or is gone: the item changed. */
class NativeItemChangedException : NativeSaveException("The item changed since it was read.") {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_item_changed)
}

/** A part the command changes has values that are also there, which no screen shows yet. */
class NativeItemConflictException : NativeSaveException("The item has values that are also there.") {
    override val title: TextHolder
        get() = TextHolder.Formatted(
            format = Res.string.error_native_item_conflict,
            argument = TextHolder.Res(Res.string.native_conflicts_title),
        )
}

/** The command cannot write to a native account yet. */
class NativeAccountNotSupportedException : NativeSaveException("Native accounts do not support this yet.") {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_not_supported)
}

/**
 * The request brings a file into a native account that is staged for an upload already, as an
 * import does: a native account seals a file from its source before its save, and an import of
 * files is not built yet.
 */
class NativeAttachmentNotSupportedException :
    NativeSaveException(
        "Native accounts do not support importing attachments yet.",
    ) {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_attachments_not_supported)
}

/**
 * The request moves an item between two collections of a native account, which writes where
 * it came from (`/movedFrom`): not built yet.
 */
class NativeMoveNotSupportedException : NativeSaveException("Native accounts do not support moving items yet.") {
    override val title: TextHolder
        get() = TextHolder.Res(Res.string.error_native_move_not_supported)
}

/** The host refused to sign a `purge`: nothing is deleted. */
class NativePurgeRefusedException(
    override val title: TextHolder = TextHolder.Res(Res.string.error_native_purge_refused),
) : NativeSaveException("The purge is refused.")

/** The save was refused for [reason]; the same save would be refused again. */
class NativeSaveRefusedException(val reason: NativeRefusal) : NativeSaveException("The save is refused: $reason.") {
    override val title: TextHolder.Res
        get() = TextHolder.Res(
            when (reason) {
                NativeRefusal.NoAccount -> Res.string.error_native_refused_no_account
                NativeRefusal.NotEnrolled -> Res.string.error_native_refused_not_enrolled
                NativeRefusal.Stopped -> Res.string.error_native_refused_stopped
                NativeRefusal.BelowMinimum -> Res.string.error_native_refused_too_old
                NativeRefusal.NoEdit -> Res.string.error_native_refused_no_edit
                NativeRefusal.NoKey -> Res.string.error_native_refused_no_key
                NativeRefusal.NoSuchRow -> Res.string.error_native_refused_item_missing
                NativeRefusal.RowExists -> Res.string.error_native_refused_item_exists
                NativeRefusal.CollectionNotNamed -> Res.string.native_collection_save_choose
                NativeRefusal.NotAnId -> Res.string.error_native_refused_invalid_id
                NativeRefusal.NotAPart -> Res.string.error_native_refused_unknown_field
                NativeRefusal.PathTwice -> Res.string.error_native_refused_duplicate_field
                NativeRefusal.ValueNotHeld -> Res.string.error_native_refused_value_not_received
                NativeRefusal.ValueTooLarge -> Res.string.error_native_refused_value_too_large
                NativeRefusal.PathTooLarge -> Res.string.error_native_refused_change_too_large
                NativeRefusal.BlobOfAnotherItem -> Res.string.error_native_refused_attachment_wrong_item
                NativeRefusal.FileNotSealed -> Res.string.error_native_refused_attachment_not_encrypted
                NativeRefusal.NotInFormat -> Res.string.error_native_refused_unsupported_type
            },
        )
}
