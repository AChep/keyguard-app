package com.artemchep.keyguard.util.googledrive.internal

import com.artemchep.keyguard.util.googledrive.GoogleDriveException
import com.artemchep.keyguard.util.googledrive.GoogleDriveFile
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileVersion
import com.artemchep.keyguard.util.googledrive.GoogleDriveFileQuery
import com.artemchep.keyguard.util.googledrive.GoogleDriveOperation
import com.artemchep.keyguard.util.googledrive.GoogleDriveUser
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlin.time.Instant

internal val GoogleDriveJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/** The file fields that every request asks for. */
internal const val FILE_FIELDS =
    "id,name,mimeType,size,createdTime,modifiedTime,headRevisionId,md5Checksum,parents,trashed,appProperties"

@Serializable
internal class DriveFileDto(
    val id: String,
    val name: String = "",
    val mimeType: String = "",
    /** An int64, which the API sends as a string. */
    val size: String? = null,
    val createdTime: String? = null,
    val modifiedTime: String? = null,
    val headRevisionId: String? = null,
    val md5Checksum: String? = null,
    val parents: List<String> = emptyList(),
    val trashed: Boolean = false,
    val appProperties: Map<String, String> = emptyMap(),
)

/** The fields of a [DriveV2FileDto] that every v2 request asks for. */
internal const val FILE_VERSION_FIELDS = "id,etag,headRevisionId,fileSize,modifiedDate,labels/trashed"

/** A file of the Drive API v2, which honours `If-Match` on uploads. */
@Serializable
internal class DriveV2FileDto(
    val id: String,
    val etag: String? = null,
    val headRevisionId: String? = null,
    /** An int64, which the API sends as a string. */
    val fileSize: String? = null,
    val modifiedDate: String? = null,
    val labels: DriveV2LabelsDto = DriveV2LabelsDto(),
)

@Serializable
internal class DriveV2LabelsDto(
    val trashed: Boolean = false,
)

@Serializable
internal class DriveFileListDto(
    val files: List<DriveFileDto> = emptyList(),
    val nextPageToken: String? = null,
)

@Serializable
internal class DriveAboutDto(
    val user: DriveUserDto,
)

@Serializable
internal class DriveUserDto(
    val permissionId: String,
    val emailAddress: String? = null,
    val displayName: String? = null,
)

@Serializable
internal class DriveGeneratedIdsDto(
    val ids: List<String> = emptyList(),
)

@Serializable
internal class DriveNewFileDto(
    val id: String? = null,
    val name: String,
    val mimeType: String? = null,
    val parents: List<String>,
    val appProperties: Map<String, String>? = null,
)

@Serializable
internal class DriveFilePropertiesDto(
    val appProperties: Map<String, String>,
)

@Serializable
internal class DriveErrorResponseDto(
    val error: DriveErrorDto? = null,
)

@Serializable
internal class DriveErrorDto(
    val code: Int? = null,
    val status: String? = null,
    val errors: List<DriveErrorItemDto> = emptyList(),
)

@Serializable
internal class DriveErrorItemDto(
    val reason: String? = null,
    @SerialName("domain")
    val domain: String? = null,
)

internal fun DriveFileDto.toModel(
    operation: GoogleDriveOperation,
): GoogleDriveFile = GoogleDriveFile(
    id = id,
    name = name,
    mimeType = mimeType,
    size = size?.let { value ->
        value.toLongOrNull()?.takeIf { it >= 0L }
            ?: throw GoogleDriveException.Protocol(operation, id, "invalid file size")
    },
    createdTime = createdTime?.let { parseTime(operation, id, it) },
    modifiedTime = modifiedTime?.let { parseTime(operation, id, it) },
    headRevisionId = headRevisionId,
    md5Checksum = md5Checksum,
    parents = parents,
    trashed = trashed,
    appProperties = appProperties,
)

internal fun DriveV2FileDto.toModel(
    operation: GoogleDriveOperation,
): GoogleDriveFileVersion = GoogleDriveFileVersion(
    id = id,
    etag = etag
        ?.takeIf { it.isNotBlank() }
        ?: throw GoogleDriveException.Protocol(operation, id, "the file has no entity tag"),
    headRevisionId = headRevisionId,
    size = fileSize?.let { value ->
        value.toLongOrNull()?.takeIf { it >= 0L }
            ?: throw GoogleDriveException.Protocol(operation, id, "invalid file size")
    },
    modifiedTime = modifiedDate?.let { parseTime(operation, id, it) },
    trashed = labels.trashed,
)

internal fun DriveUserDto.toModel(): GoogleDriveUser = GoogleDriveUser(
    permissionId = permissionId,
    emailAddress = emailAddress,
    displayName = displayName,
)

private fun parseTime(
    operation: GoogleDriveOperation,
    fileId: String,
    value: String,
): Instant = try {
    Instant.parse(value)
} catch (e: IllegalArgumentException) {
    throw GoogleDriveException.Protocol(operation, fileId, "invalid timestamp", cause = e)
}

internal inline fun <reified T> decodeDriveJson(
    operation: GoogleDriveOperation,
    fileId: String?,
    text: String,
): T = try {
    GoogleDriveJson.decodeFromString<T>(text)
} catch (e: SerializationException) {
    throw GoogleDriveException.Protocol(operation, fileId, "invalid JSON response", cause = e)
} catch (e: IllegalArgumentException) {
    throw GoogleDriveException.Protocol(operation, fileId, "invalid JSON response", cause = e)
}

/** Parses the error body of a failed request; null if there is none. */
internal fun parseDriveErrorOrNull(
    text: String?,
): DriveErrorDto? {
    if (text.isNullOrBlank()) {
        return null
    }
    return try {
        GoogleDriveJson.decodeFromString<DriveErrorResponseDto>(text).error
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

@Suppress("CyclomaticComplexMethod")
internal fun mapGoogleDriveError(
    operation: GoogleDriveOperation,
    fileId: String?,
    statusCode: Int,
    error: DriveErrorDto?,
): GoogleDriveException {
    val reason = error?.errors?.firstNotNullOfOrNull { it.reason } ?: error?.status
    return when {
        statusCode == STATUS_UNAUTHORIZED ->
            GoogleDriveException.AuthenticationFailed(operation, fileId, statusCode, reason)

        statusCode == STATUS_NOT_FOUND ->
            GoogleDriveException.NotFound(operation, fileId, statusCode, reason)

        statusCode == STATUS_CONFLICT || reason == REASON_FILE_ID_IN_USE ->
            GoogleDriveException.AlreadyExists(operation, fileId, statusCode, reason)

        statusCode == STATUS_PRECONDITION_FAILED ->
            GoogleDriveException.PreconditionFailed(operation, fileId, statusCode, reason)

        statusCode == STATUS_RANGE_NOT_SATISFIABLE ->
            GoogleDriveException.InvalidRange(operation, fileId, statusCode, reason)

        statusCode == STATUS_TOO_MANY_REQUESTS ||
            statusCode == STATUS_REQUEST_TIMEOUT ||
            statusCode >= STATUS_SERVER_ERROR ||
            reason in RATE_LIMIT_REASONS ->
            GoogleDriveException.Transient(operation, fileId, statusCode, reason)

        reason == REASON_STORAGE_QUOTA_EXCEEDED ->
            GoogleDriveException.QuotaExceeded(operation, fileId, statusCode, reason)

        statusCode == STATUS_FORBIDDEN ->
            GoogleDriveException.PermissionDenied(operation, fileId, statusCode, reason)

        else -> GoogleDriveException.Protocol(
            operation = operation,
            fileId = fileId,
            detail = "unexpected response",
            statusCode = statusCode,
            reason = reason,
        )
    }
}

/**
 * Renders a query for the `q` parameter. String literals are quoted with
 * `'`, so `\` and `'` inside them are escaped.
 */
internal fun GoogleDriveFileQuery.toDriveQuery(): String = buildList {
    add("trashed = false")
    parentId?.let { add("'${it.escapeDriveQuery()}' in parents") }
    name?.let { add("name = '${it.escapeDriveQuery()}'") }
    mimeType?.let { add("mimeType = '${it.escapeDriveQuery()}'") }
    excludeMimeType?.let { add("mimeType != '${it.escapeDriveQuery()}'") }
    appProperty?.let { property ->
        add(
            "appProperties has { key='${property.key.escapeDriveQuery()}' " +
                "and value='${property.value.escapeDriveQuery()}' }",
        )
    }
}.joinToString(separator = " and ")

private fun String.escapeDriveQuery(): String = this
    .replace("\\", "\\\\")
    .replace("'", "\\'")

internal const val STATUS_OK = 200
internal const val STATUS_PARTIAL_CONTENT = 206
internal const val STATUS_NOT_FOUND = 404
private const val STATUS_UNAUTHORIZED = 401
private const val STATUS_FORBIDDEN = 403
private const val STATUS_REQUEST_TIMEOUT = 408
private const val STATUS_CONFLICT = 409
private const val STATUS_PRECONDITION_FAILED = 412
private const val STATUS_RANGE_NOT_SATISFIABLE = 416
private const val STATUS_TOO_MANY_REQUESTS = 429
private const val STATUS_SERVER_ERROR = 500

private const val REASON_FILE_ID_IN_USE = "fileIdInUse"
private const val REASON_STORAGE_QUOTA_EXCEEDED = "storageQuotaExceeded"

private val RATE_LIMIT_REASONS = setOf(
    "rateLimitExceeded",
    "userRateLimitExceeded",
)
