package com.artemchep.keyguard.common.model

/**
 * The action to offer for an account sync failure. This does not decide whether
 * a provider can safely repeat a request or retry an individual item.
 */
enum class SyncRecovery {
    RETRY,
    REVIEW,
    SIGN_IN,
    RESTORE_DATABASE_ACCESS,
    REPLACE_CERTIFICATE,
    RECONNECT_DRIVE,
    UPDATE_DATABASE_CREDENTIALS,
    EDIT_WEBDAV,
    EDIT_S3,
    ;

    val allowsManualSync: Boolean
        get() = when (this) {
            REVIEW, SIGN_IN -> false
            else -> true
        }
}

/** Stable storage codes, independent of display strings and navigation. */
enum class SyncFailureCause(val code: String) {
    SYNC("sync"),
    REFRESH_REJECTED("refresh_rejected"),
    SESSION_UNAUTHORIZED("session_unauthorized"),
    UNTRUSTED_PROFILE("untrusted_profile"),
    FILE_DENIED("file_denied"),
    FILE_MISSING("file_missing"),
    FILE_CHANGED("file_changed"),
    WRONG_FILE("wrong_file"),
    CERTIFICATE_MISSING("certificate_missing"),
    DATABASE_CREDENTIALS("database_credentials"),
    WEBDAV_AUTHORIZATION("webdav_authorization"),
    S3_AUTHORIZATION("s3_authorization"),
    S3_ACCESS_DENIED("s3_access_denied"),
    S3_REGION("s3_region"),
    DRIVE_AUTHORIZATION("drive_authorization"),
    STORAGE_MISSING("storage_missing"),
    STORAGE_DENIED("storage_denied"),
    STORAGE_FULL("storage_full"),
    CLOCK_SKEW("clock_skew"),
    DRIVE_UNAVAILABLE("drive_unavailable"),
    DRIVE_TRASHED("drive_trashed"),
    UNKNOWN("unknown"),
    ;

    val needsSignIn: Boolean
        get() = this == REFRESH_REJECTED || this == SESSION_UNAUTHORIZED

    companion object {
        fun decode(code: String?): SyncFailureCause? =
            code?.let { value -> entries.find { it.code == value } ?: UNKNOWN }
    }
}
