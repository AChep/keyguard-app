package com.artemchep.keyguard.common.service.attachment.offline

/** Why this device keeps an attachment offline now. */
enum class AttachmentOfflineKeptBy(
    val code: String,
) {
    /** The user pinned the attachment by hand. */
    PINNED("pinned"),

    /** The setting that keeps every attachment offline pinned it. */
    RULE("rule"),
    ;

    companion object {
        fun of(code: String): AttachmentOfflineKeptBy =
            entries.firstOrNull { it.code == code }
            // A code written by a newer app version reads as a pin by hand,
            // so no setting of this version removes a copy it does not know.
                ?: PINNED
    }
}
