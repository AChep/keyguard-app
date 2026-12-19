package com.artemchep.keyguard.feature.send.add

import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.create.CreateSendRequest
import com.artemchep.keyguard.feature.auth.common.util.ValidationEmail
import com.artemchep.keyguard.feature.auth.common.util.validateEmail
import com.artemchep.keyguard.feature.editor.attachment.AttachmentItemStateConfig
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.presentation.editor.ValidationIssue
import com.artemchep.keyguard.res.*
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal const val MAX_DELETION_DAYS = 31

internal fun SendAccess.recipients() = emails.split(',').map(String::trim).filter(String::isNotEmpty)

private fun SendDate.instant(now: Instant): Instant? = when {
    duration == null -> date?.toInstant(TimeZone.currentSystemDefault())
    duration.isInfinite() -> null
    else -> now + duration
}

internal suspend fun TranslatorScope.sendChecks(
    args: SendAddRoute.Args,
    copying: () -> Boolean = { false },
    hasPassword: () -> Boolean,
): (SendInput) -> List<ValidationIssue> {
    val password = ValidationIssue(
        SendFields.passwordId,
        translate(Res.string.password),
        translate(Res.string.error_must_not_be_blank),
    )
    val emails = ValidationIssue(
        SendFields.emailsId,
        translate(Res.string.addsend_auth_emails_label),
        translate(Res.string.editor_invalid_recipients),
    )
    val file = ValidationIssue(
        SendFields.attachmentId,
        translate(Res.string.file),
        translate(Res.string.select_file),
    )
    val fileName = file.copy(message = translate(Res.string.error_must_not_be_blank))
    val restoredFile = file.copy(message = translate(Res.string.editor_send_file_restored))
    val futureDate = translate(Res.string.editor_send_future_date)
    val expiration = ValidationIssue(
        SendFields.expirationId,
        translate(Res.string.expiration_date),
        translate(Res.string.editor_expiration_after_deletion),
    )
    val deletion = ValidationIssue(
        SendFields.deletionId,
        translate(Res.string.deletion_date),
        translate(Res.string.error_must_be_less_than_days, MAX_DELETION_DAYS),
    )
    return { input ->
        buildList {
            val isCopy = copying()
            val existing = args.initialValue.takeUnless { isCopy }
            if (args.type == DSend.Type.File) {
                when {
                    existing?.file != null && input.file.uri != null -> add(restoredFile)
                    !canSaveFileSend(input.file, existing) -> add(if (input.file.uri == null) file else fileName)
                }
            }
            when (input.access.mode) {
                DSend.AuthType.None -> Unit
                DSend.AuthType.Password -> if (!hasPassword() && input.access.password.isBlank()) add(password)
                DSend.AuthType.Email -> if (!input.access.hasValidRecipients()) add(emails)
            }
            checkDates(input, deletion, expiration, futureDate.takeIf { isCopy })
        }
    }
}

private fun MutableList<ValidationIssue>.checkDates(
    input: SendInput,
    deletion: ValidationIssue,
    expiration: ValidationIssue,
    futureDate: String?,
) {
    val now = Clock.System.now()
    val deleted = input.deletion.instant(now)
    when {
        futureDate != null && (deleted == null || deleted <= now) -> add(deletion.copy(message = futureDate))
        deleted != null && deleted > now + MAX_DELETION_DAYS.days -> add(deletion)
    }
    val expires = input.expiration.instant(now) ?: return
    when {
        futureDate != null && expires <= now -> add(expiration.copy(message = futureDate))
        deleted != null && expires > deleted -> add(expiration)
    }
}

private fun SendAccess.hasValidRecipients(): Boolean {
    val addresses = recipients()
    return addresses.isNotEmpty() && addresses.all { validateEmail(it) == ValidationEmail.OK }
}

private fun canSaveFileSend(
    file: CreateSendRequest.File,
    initialValue: DSend?,
): Boolean = initialValue?.file != null || (file.uri != null && !file.name.isNullOrBlank())

internal fun existingSendFileAttachmentConfig(file: DSend.File): AttachmentItemStateConfig = AttachmentItemStateConfig(
    id = file.id,
    size = file.sizeName ?: file.size?.let(::humanReadableByteCountBin),
    synced = true,
    editable = false,
)
