package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.util.hasWatch
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import org.jetbrains.compose.resources.StringResource

internal val SyncRecovery.actionTitle: StringResource
    get() = when (this) {
        SyncRecovery.REVIEW -> Res.string.syncstatus_action_review
        SyncRecovery.RETRY -> Res.string.retry
        SyncRecovery.SIGN_IN -> Res.string.account_action_sign_in_title
        SyncRecovery.RESTORE_DATABASE_ACCESS -> Res.string.keepass_restore_access
        SyncRecovery.REPLACE_CERTIFICATE -> Res.string.client_certificate_replace
        SyncRecovery.RECONNECT_DRIVE -> Res.string.syncstatus_action_reconnect_drive
        SyncRecovery.UPDATE_DATABASE_CREDENTIALS -> Res.string.keepass_credentials_update
        SyncRecovery.EDIT_WEBDAV -> Res.string.syncstatus_action_edit_webdav
        SyncRecovery.EDIT_S3 -> Res.string.syncstatus_action_edit_s3
    }

// These repairs open Account first. The account screen names the specific action.
internal val SyncRecovery.statusActionTitle: StringResource
    get() = when (this) {
        SyncRecovery.RECONNECT_DRIVE, SyncRecovery.EDIT_S3, SyncRecovery.EDIT_WEBDAV,
        SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
        -> Res.string.syncstatus_action_review

        else -> actionTitle
    }

internal fun SyncRecovery.isAvailable(platform: Platform = CurrentPlatform): Boolean = when (this) {
    SyncRecovery.REPLACE_CERTIFICATE, SyncRecovery.RECONNECT_DRIVE,
    SyncRecovery.UPDATE_DATABASE_CREDENTIALS, SyncRecovery.EDIT_WEBDAV, SyncRecovery.EDIT_S3,
    SyncRecovery.REVIEW,
    -> !platform.hasWatch()

    SyncRecovery.RETRY, SyncRecovery.SIGN_IN -> true

    SyncRecovery.RESTORE_DATABASE_ACCESS -> platform is Platform.Mobile.Android && !platform.hasWatch()
}

fun SyncRecovery.messageResource(cause: SyncFailureCause?): StringResource? = when (this) {
    SyncRecovery.REVIEW -> when (cause) {
        SyncFailureCause.UNTRUSTED_PROFILE -> Res.string.syncstatus_issue_untrusted_profile_text

        SyncFailureCause.DRIVE_AUTHORIZATION, SyncFailureCause.DRIVE_UNAVAILABLE ->
            Res.string.error_google_drive_unavailable

        SyncFailureCause.VAULT_FORMAT -> Res.string.native_account_reader_required

        SyncFailureCause.VAULT_TOO_NEW -> Res.string.native_account_too_old

        SyncFailureCause.DEVICE_REMOVED -> Res.string.native_device_this_removed_text

        SyncFailureCause.RELAY_INCOMPATIBLE -> cause.problemMessage()

        else -> Res.string.syncstatus_issue_unknown_text
    }

    SyncRecovery.SIGN_IN -> Res.string.syncstatus_issue_sign_in_required_text

    else -> cause.problemMessage()
}

/** What went wrong, in a sentence; null for a cause that has none of its own. */
internal fun SyncFailureCause?.problemMessage(): StringResource? = when (this) {
    SyncFailureCause.UNTRUSTED_PROFILE -> Res.string.syncstatus_issue_untrusted_profile_text
    SyncFailureCause.STORAGE_MISSING -> Res.string.syncstatus_issue_storage_missing_text
    SyncFailureCause.STORAGE_DENIED -> Res.string.syncstatus_issue_storage_denied_text
    SyncFailureCause.STORAGE_FULL -> Res.string.syncstatus_issue_storage_full_text
    SyncFailureCause.CLOCK_SKEW -> Res.string.syncstatus_issue_clock_skew_text
    SyncFailureCause.FILE_DENIED -> Res.string.syncstatus_issue_file_denied_text
    SyncFailureCause.FILE_MISSING -> Res.string.syncstatus_issue_file_missing_text
    SyncFailureCause.WRONG_FILE -> Res.string.syncstatus_issue_wrong_file_text
    SyncFailureCause.FILE_CHANGED -> Res.string.syncstatus_issue_file_changed_text
    SyncFailureCause.CERTIFICATE_MISSING -> Res.string.client_certificate_system_missing_note
    SyncFailureCause.DATABASE_CREDENTIALS -> Res.string.import_error_wrong_password_or_key_file
    else -> remoteStorageMessage()
}

private fun SyncFailureCause?.remoteStorageMessage(): StringResource? = when (this) {
    SyncFailureCause.WEBDAV_AUTHORIZATION -> Res.string.syncstatus_issue_webdav_authorization_text
    SyncFailureCause.S3_ACCESS_DENIED -> Res.string.syncstatus_issue_s3_access_denied_text
    SyncFailureCause.S3_AUTHORIZATION -> Res.string.syncstatus_issue_s3_authorization_text
    SyncFailureCause.S3_REGION -> Res.string.syncstatus_issue_s3_region_text
    SyncFailureCause.DRIVE_AUTHORIZATION -> Res.string.syncstatus_issue_drive_authorization_text
    SyncFailureCause.DRIVE_TRASHED -> Res.string.error_google_drive_file_trashed
    else -> relayMessage()
}

private fun SyncFailureCause?.relayMessage(): StringResource? = when (this) {
    SyncFailureCause.RELAY_REFUSED -> Res.string.native_sync_relay_error_refused
    SyncFailureCause.RELAY_INCOMPATIBLE -> Res.string.app_link_status_relay_incompatible
    SyncFailureCause.RELAY_BUSY -> Res.string.native_sync_relay_error_busy
    SyncFailureCause.RELAY_NETWORK -> Res.string.native_sync_relay_error_network
    SyncFailureCause.RELAY_OTHER -> Res.string.native_sync_relay_error_other
    else -> null
}
