package com.artemchep.keyguard.util.googledrive

enum class GoogleDriveOperation {
    About,
    GetFile,
    Download,
    List,
    GenerateIds,
    CreateFolder,
    CreateFile,
    UpdateFile,
    DeleteFile,
}

/**
 * A failed Google Drive request. [retryable] failures may succeed when the
 * request is sent again later.
 */
sealed class GoogleDriveException(
    val operation: GoogleDriveOperation,
    val fileId: String?,
    val statusCode: Int?,
    /** The reason that Drive gave, such as `storageQuotaExceeded`. */
    val reason: String?,
    val retryable: Boolean,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class NotFound(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "the file was not found", statusCode, reason),
    )

    /** A file with the requested ID exists already. */
    class AlreadyExists(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "the file exists already", statusCode, reason),
    )

    /** The file changed since the version that a conditional request named. */
    class PreconditionFailed(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "the file has changed", statusCode, reason),
    )

    /** The access token was rejected, also after a refresh. */
    class AuthenticationFailed(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "authentication failed", statusCode, reason),
    )

    class PermissionDenied(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "permission denied", statusCode, reason),
    )

    /** The user's storage is full. */
    class QuotaExceeded(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "the storage quota is exceeded", statusCode, reason),
    )

    class InvalidRange(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = false,
        message = message(operation, "the requested range is not satisfiable", statusCode, reason),
    )

    /** A network failure, a rate limit or a server error. */
    class Transient(
        operation: GoogleDriveOperation,
        fileId: String?,
        statusCode: Int? = null,
        reason: String? = null,
        cause: Throwable? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = true,
        message = message(operation, "a transient error occurred", statusCode, reason),
        cause = cause,
    )

    /** The server sent a response that the client does not understand. */
    class Protocol(
        operation: GoogleDriveOperation,
        fileId: String?,
        detail: String,
        statusCode: Int? = null,
        reason: String? = null,
        retryable: Boolean = false,
        cause: Throwable? = null,
    ) : GoogleDriveException(
        operation = operation,
        fileId = fileId,
        statusCode = statusCode,
        reason = reason,
        retryable = retryable,
        message = message(operation, detail, statusCode, reason),
        cause = cause,
    )
}

private fun message(
    operation: GoogleDriveOperation,
    detail: String,
    statusCode: Int?,
    reason: String?,
): String = buildString {
    append("Google Drive ")
    append(operation.name)
    append(" failed: ")
    append(detail)
    if (statusCode != null || reason != null) {
        append(" (")
        append(listOfNotNull(statusCode?.let { "HTTP $it" }, reason).joinToString())
        append(")")
    }
}
