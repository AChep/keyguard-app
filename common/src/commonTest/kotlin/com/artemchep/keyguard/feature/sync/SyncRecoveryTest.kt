package com.artemchep.keyguard.feature.sync

import com.artemchep.keyguard.common.exception.GoogleDriveUnavailableException
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.service.database.vault.BitwardenMetaToStringAdapter
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.feature.auth.keepass.validateDatabaseCredentials
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.keePassCause
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.util.s3.S3Exception
import com.artemchep.keyguard.util.s3.S3Operation
import com.artemchep.keyguard.util.webdav.WebDavException
import com.artemchep.keyguard.util.webdav.WebDavOperation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class SyncRecoveryTest {
    @Test
    fun `database password may be empty only with a key file`() {
        fun errors(
            mode: String,
            password: String = "",
        ) = validateDatabaseCredentials(mapOf("keyMode" to mode, "password" to password))
        assertTrue("password" in errors("none"))
        assertTrue(errors("none", "secret").isEmpty())
        assertTrue(errors("keep").isEmpty())
        assertTrue(errors("pick").isEmpty())
    }

    @Test
    fun `provider repairs require the right provider and are omitted on watches`() {
        val now = Instant.fromEpochSeconds(1)
        val watch = Platform.Mobile.Android(isChromebook = false, isWatch = true, sdk = 36)
        val repairs = mapOf(
            SyncFailureCause.CERTIFICATE_MISSING to SyncRecovery.REPLACE_CERTIFICATE,
            SyncFailureCause.DATABASE_CREDENTIALS to SyncRecovery.UPDATE_DATABASE_CREDENTIALS,
            SyncFailureCause.DRIVE_AUTHORIZATION to SyncRecovery.RECONNECT_DRIVE,
            SyncFailureCause.S3_AUTHORIZATION to SyncRecovery.EDIT_S3,
            SyncFailureCause.S3_REGION to SyncRecovery.EDIT_S3,
            SyncFailureCause.WEBDAV_AUTHORIZATION to SyncRecovery.EDIT_WEBDAV,
        )
        for ((cause, action) in repairs) {
            val meta = BitwardenMeta(
                accountId = "account",
                lastSyncResult = BitwardenMeta.LastSyncResult.Failure(now, causeCode = cause.code),
            )
            val domain = meta.toDomain()
            val result = assertIs<DMeta.LastSyncResult.Failure>(domain.lastSyncResult)
            assertEquals(action, result.recovery)
            assertFalse(action.isAvailable(watch))
            assertTrue(action.isAvailable(Platform.Desktop.Windows))
            assertTrue(action.isAvailable(Platform.Mobile.Ios.Native))
            val wrong = if (action == SyncRecovery.REPLACE_CERTIFICATE) AccountType.KEEPASS else AccountType.BITWARDEN
            val mismatch = assertIs<DMeta.LastSyncResult.Failure>(domain.forProvider(wrong).lastSyncResult)
            assertEquals(SyncRecovery.REVIEW, mismatch.recovery)
            if (action == SyncRecovery.RECONNECT_DRIVE) {
                val unavailable = meta.toDomain(driveAvailable = false)
                val failure = assertIs<DMeta.LastSyncResult.Failure>(unavailable.lastSyncResult)
                assertEquals(SyncRecovery.REVIEW, failure.recovery)
            }
        }
    }

    @Test
    fun `old failure records map to one action without parsing their reason`() {
        val json = createApplicationJson()
        fun recovery(fields: String): SyncRecovery {
            val failure = json.decodeFromString<BitwardenMeta.LastSyncResult.Failure>(
                """{"timestamp":"2025-01-01T00:00:00Z","reason":"invalid_grant"$fields}""",
            )
            val meta = BitwardenMeta(accountId = "account", lastSyncResult = failure).toDomain()
            return assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult).recovery
        }
        assertEquals(SyncRecovery.RETRY, recovery(""))
        assertEquals(SyncRecovery.SIGN_IN, recovery(""","requiresAuthentication":true"""))
        assertEquals(SyncRecovery.RESTORE_DATABASE_ACCESS, recovery(""","requiresFileAccess":true"""))
        assertEquals(
            SyncRecovery.SIGN_IN,
            recovery(""","requiresAuthentication":true,"requiresFileAccess":true"""),
        )
    }

    @Test
    fun `document recovery is available on Android outside Wear OS`() {
        val phone = Platform.Mobile.Android(isChromebook = false, isWatch = false, sdk = 36)
        val restore = SyncRecovery.RESTORE_DATABASE_ACCESS
        assertTrue(restore.isAvailable(phone))
        assertFalse(restore.isAvailable(phone.copy(isWatch = true)))
        assertFalse(restore.isAvailable(Platform.Desktop.Windows))
        assertFalse(restore.isAvailable(Platform.Mobile.Ios.Native))
    }

    @Test
    fun `an untrusted profile takes precedence over a legacy sign in flag`() {
        val meta = BitwardenMeta(
            accountId = "account",
            lastSyncResult = BitwardenMeta.LastSyncResult.Failure(
                timestamp = Instant.fromEpochSeconds(1),
                causeCode = SyncFailureCause.UNTRUSTED_PROFILE.code,
                requiresAuthentication = true,
            ),
        )
        val failure = assertIs<DMeta.LastSyncResult.Failure>(meta.toDomain().lastSyncResult)
        assertEquals(SyncRecovery.REVIEW, failure.recovery)
        assertFalse(failure.recovery.allowsManualSync)
        assertEquals(
            Res.string.syncstatus_issue_untrusted_profile_text,
            failure.recovery.messageResource(failure.cause),
        )
        assertFalse(SyncRecovery.SIGN_IN.allowsManualSync)
        assertTrue(SyncRecovery.RETRY.allowsManualSync)
    }

    @Test
    fun `new codes take precedence over contradictory legacy flags and unknown codes require review`() {
        val now = Instant.parse("2025-01-01T00:00:00Z")
        val adapter = BitwardenMetaToStringAdapter(createApplicationJson())
        val failure = BitwardenMeta.LastSyncResult.Failure(
            timestamp = now,
            reason = "private",
            requiresAuthentication = true,
            causeCode = "future_cause",
        )
        val meta = BitwardenMeta("account", lastSyncResult = failure)
        val decoded = adapter.decode(adapter.encode(meta))
        assertEquals(meta, decoded)
        val result = assertIs<DMeta.LastSyncResult.Failure>(decoded.toDomain().lastSyncResult)
        assertEquals(SyncRecovery.REVIEW, result.recovery)
        assertEquals(null, result.reason)
        val known = meta.copy(lastSyncResult = failure.copy(causeCode = "sync"))
        val mapped = assertIs<DMeta.LastSyncResult.Failure>(known.toDomain().lastSyncResult)
        assertEquals(SyncRecovery.RETRY, mapped.recovery)
        val watch = Platform.Mobile.Android(isChromebook = false, isWatch = true, sdk = 36)
        assertFalse(SyncRecovery.REVIEW.isAvailable(watch))
        assertTrue(SyncRecovery.SIGN_IN.isAvailable(watch))
    }

    @Test
    fun `a rejected Drive client explains why reconnect is unavailable`() {
        val cause = GoogleDriveUnavailableException().keePassCause()
        val failure = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), causeCode = cause.code)
        val meta = BitwardenMeta("account", lastSyncResult = failure).toDomain()
        val result = assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult)
        assertEquals(SyncRecovery.REVIEW, result.recovery)
        assertEquals(
            Res.string.error_google_drive_unavailable,
            result.recovery.messageResource(result.cause),
        )
    }

    @Test
    fun `status links to account review while account actions name the repair`() {
        val actions = mapOf(
            SyncRecovery.RECONNECT_DRIVE to Res.string.syncstatus_action_reconnect_drive,
            SyncRecovery.EDIT_WEBDAV to Res.string.syncstatus_action_edit_webdav,
            SyncRecovery.EDIT_S3 to Res.string.syncstatus_action_edit_s3,
            SyncRecovery.UPDATE_DATABASE_CREDENTIALS to Res.string.keepass_credentials_update,
        )
        for ((recovery, title) in actions) {
            assertEquals(Res.string.syncstatus_action_review, recovery.statusActionTitle)
            assertEquals(title, recovery.actionTitle)
        }
    }

    @Test
    fun `recovery messages distinguish the required changes`() {
        val messages = mapOf(
            SyncFailureCause.S3_REGION to Res.string.syncstatus_issue_s3_region_text,
            SyncFailureCause.S3_AUTHORIZATION to Res.string.syncstatus_issue_s3_authorization_text,
            SyncFailureCause.S3_ACCESS_DENIED to Res.string.syncstatus_issue_s3_access_denied_text,
            SyncFailureCause.WRONG_FILE to Res.string.syncstatus_issue_wrong_file_text,
            SyncFailureCause.DATABASE_CREDENTIALS to Res.string.import_error_wrong_password_or_key_file,
        )
        for ((cause, message) in messages) {
            val failure = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), causeCode = cause.code)
            val meta = BitwardenMeta("account", lastSyncResult = failure).toDomain()
            val result = assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult)
            assertEquals(message, result.recovery.messageResource(result.cause))
        }
    }

    @Test
    fun `every cause has a message except for a plain sync failure`() {
        val messages = SyncFailureCause.entries.associateWith { cause ->
            val failure = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), causeCode = cause.code)
            val meta = BitwardenMeta("account", lastSyncResult = failure).toDomain()
            val result = assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult)
            result.recovery.messageResource(result.cause)
        }
        assertEquals(setOf(SyncFailureCause.SYNC), messages.filterValues { it == null }.keys)
        // Only a cause this version does not know may say so.
        assertEquals(
            setOf(SyncFailureCause.UNKNOWN),
            messages.filterValues { it == Res.string.syncstatus_issue_unknown_text }.keys,
        )
    }

    @Test
    fun `a native vault that another sync cannot help says why and offers a review`() {
        val messages = mapOf(
            "vault_format" to Res.string.native_account_reader_required,
            "vault_too_new" to Res.string.native_account_too_old,
            "device_removed" to Res.string.native_device_this_removed_text,
        )
        for ((code, message) in messages) {
            val failure = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), causeCode = code)
            val meta = BitwardenMeta("account", lastSyncResult = failure).toDomain().forProvider(AccountType.NATIVE)
            val result = assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult)
            assertEquals(code, result.cause?.code)
            assertEquals(SyncRecovery.REVIEW, result.recovery)
            assertFalse(result.recovery.allowsManualSync)
            assertEquals(message, result.recovery.messageResource(result.cause))
        }
    }

    @Test
    fun `a relay out of reach says why and offers a retry unless this version cannot use it`() {
        val messages = mapOf(
            "relay_refused" to Res.string.native_sync_relay_error_refused,
            "relay_busy" to Res.string.native_sync_relay_error_busy,
            "relay_network" to Res.string.native_sync_relay_error_network,
            "relay_other" to Res.string.native_sync_relay_error_other,
            "relay_incompatible" to Res.string.app_link_status_relay_incompatible,
        )
        for ((code, message) in messages) {
            val failure = BitwardenMeta.LastSyncResult.Failure(Instant.fromEpochSeconds(1), causeCode = code)
            val meta = BitwardenMeta("account", lastSyncResult = failure).toDomain().forProvider(AccountType.NATIVE)
            val result = assertIs<DMeta.LastSyncResult.Failure>(meta.lastSyncResult)
            assertEquals(code, result.cause?.code)
            val recovery = if (code == "relay_incompatible") SyncRecovery.REVIEW else SyncRecovery.RETRY
            assertEquals(recovery, result.recovery)
            assertEquals(message, result.recovery.messageResource(result.cause))
        }
    }

    @Test
    fun `storage credentials and permission denied are different recovery decisions`() {
        val web = WebDavException.AuthenticationFailed(WebDavOperation.Read)
        val denied = WebDavException.PermissionDenied(WebDavOperation.Read, "/file")
        assertEquals(SyncFailureCause.WEBDAV_AUTHORIZATION, web.keePassCause())
        assertEquals(SyncFailureCause.STORAGE_DENIED, denied.keePassCause())
        assertEquals(
            SyncFailureCause.STORAGE_MISSING,
            WebDavException.NotFound(WebDavOperation.Read, "/file").keePassCause(),
        )
        assertEquals(
            SyncFailureCause.STORAGE_FULL,
            S3Exception.InsufficientStorage(S3Operation.Get, "file").keePassCause(),
        )
        assertEquals(SyncFailureCause.CLOCK_SKEW, S3Exception.ClockSkew(S3Operation.Get, null).keePassCause())
        val head = S3Exception.PermissionDenied(S3Operation.Head, "file")
        assertEquals(SyncFailureCause.S3_ACCESS_DENIED, head.keePassCause())
        val s3 = S3Exception.AuthenticationFailed(S3Operation.Get)
        assertEquals(SyncFailureCause.S3_AUTHORIZATION, s3.keePassCause())
        assertEquals(SyncFailureCause.S3_REGION, S3Exception.WrongRegion(S3Operation.Get, "us-east-1").keePassCause())
        assertEquals(
            SyncFailureCause.STORAGE_DENIED,
            S3Exception.PermissionDenied(S3Operation.Get, "file").keePassCause(),
        )
    }
}
