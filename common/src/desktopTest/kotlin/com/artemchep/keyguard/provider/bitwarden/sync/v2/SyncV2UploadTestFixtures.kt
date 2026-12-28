package com.artemchep.keyguard.provider.bitwarden.sync.v2

import app.cash.sqldelight.ColumnAdapter
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.GpgUsageHistoryRequestType
import com.artemchep.keyguard.common.model.GpgUsageHistoryResponseType
import com.artemchep.keyguard.common.model.GpgKeyserverVerificationStatus
import com.artemchep.keyguard.common.model.MasterKey
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryClient
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryRequestType
import com.artemchep.keyguard.common.model.CliAgentUsageHistoryResponseType
import com.artemchep.keyguard.common.model.SshUsageHistoryRequestType
import com.artemchep.keyguard.common.model.SshUsageHistoryResponseType
import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.common.service.crypto.CipherEncryptor
import com.artemchep.keyguard.common.service.backup.BackupStatus
import com.artemchep.keyguard.common.service.database.EnumCodeToLongAdapter
import com.artemchep.keyguard.common.service.database.EnumCodeToStringAdapter
import com.artemchep.keyguard.common.service.database.InstantToLongAdapter
import com.artemchep.keyguard.common.service.database.ObjectToStringAdapter
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.common.usecase.MarkBackupAsDirty
import com.artemchep.keyguard.common.usecase.Watchdog
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCollection
import com.artemchep.keyguard.core.store.bitwarden.BitwardenEquivalentDomain
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.core.store.bitwarden.BitwardenOrganization
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.core.store.bitwarden.BitwardenSend
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.BitwardenToken
import com.artemchep.keyguard.core.store.bitwarden.ServiceToken
import com.artemchep.keyguard.crypto.CipherEncryptorImpl
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.data.AttachmentOffline
import com.artemchep.keyguard.data.BarcodeUsageHistory
import com.artemchep.keyguard.data.CipherFilter
import com.artemchep.keyguard.data.CipherUsageHistory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.data.GeneratorEmailRelay
import com.artemchep.keyguard.data.GeneratorHistory
import com.artemchep.keyguard.data.GeneratorWordlist
import com.artemchep.keyguard.data.GeneratorWordlistWord
import com.artemchep.keyguard.data.PrivilegedApp
import com.artemchep.keyguard.data.CliAgentUsageHistory
import com.artemchep.keyguard.data.SshUsageHistory
import com.artemchep.keyguard.data.GpgKeyserverState
import com.artemchep.keyguard.data.GpgUsageHistory
import com.artemchep.keyguard.data.UrlBlock
import com.artemchep.keyguard.data.UrlOverride
import com.artemchep.keyguard.data.WatchtowerThreat
import com.artemchep.keyguard.data.bitwarden.Account
import com.artemchep.keyguard.data.bitwarden.Cipher
import com.artemchep.keyguard.data.bitwarden.Collection as DbCollection
import com.artemchep.keyguard.data.bitwarden.EquivalentDomains
import com.artemchep.keyguard.data.bitwarden.Folder
import com.artemchep.keyguard.data.bitwarden.Meta
import com.artemchep.keyguard.data.bitwarden.Organization
import com.artemchep.keyguard.data.bitwarden.Profile
import com.artemchep.keyguard.data.bitwarden.Send as DbSend
import com.artemchep.keyguard.data.pwnage.AccountBreach
import com.artemchep.keyguard.data.pwnage.PasswordBreach
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.api.builder.api
import com.artemchep.keyguard.provider.bitwarden.api.builder.routeAttribute
import com.artemchep.keyguard.common.service.crypto.AsymmetricCryptoKey
import com.artemchep.keyguard.common.service.crypto.SymmetricCryptoKey2
import com.artemchep.keyguard.provider.bitwarden.codec.encrypt
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenAccountCrypto
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenKeyring
import com.artemchep.keyguard.provider.bitwarden.crypto.BitwardenSymmetricKey
import com.artemchep.keyguard.provider.bitwarden.crypto.EncStringCodec
import com.artemchep.keyguard.provider.bitwarden.entity.AttachmentEntity
import com.artemchep.keyguard.provider.bitwarden.entity.BankAccountEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherAttachmentUploadEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherDataSerializer
import com.artemchep.keyguard.provider.bitwarden.entity.CipherEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherListEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CollectionEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ConnectTokenResponse
import com.artemchep.keyguard.provider.bitwarden.entity.DriversLicenseEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FieldEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FieldTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.FolderEntity
import com.artemchep.keyguard.provider.bitwarden.entity.HibpBreachGroup
import com.artemchep.keyguard.provider.bitwarden.entity.LinkedIdTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LoginEntity
import com.artemchep.keyguard.provider.bitwarden.entity.LoginUriEntity
import com.artemchep.keyguard.provider.bitwarden.entity.PassportEntity
import com.artemchep.keyguard.provider.bitwarden.entity.PasswordHistoryEntity
import com.artemchep.keyguard.provider.bitwarden.entity.ProfileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendFileEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendFileUploadEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SendFileUploadType
import com.artemchep.keyguard.provider.bitwarden.entity.SendTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.SyncEntity
import com.artemchep.keyguard.provider.bitwarden.entity.UriMatchTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.of
import com.artemchep.keyguard.provider.bitwarden.entity.request.BankAccountRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherAttachmentCreateRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherCreateRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherDeleteRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.CipherUnarchiveRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.DriversLicenseRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.FolderRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.PassportRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.SendRequest
import com.artemchep.keyguard.provider.bitwarden.entity.request.of
import com.artemchep.keyguard.provider.bitwarden.upload.AbsolutePendingUploadLocations
import com.artemchep.keyguard.provider.bitwarden.upload.FailingPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadContent
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadScope
import com.artemchep.keyguard.provider.bitwarden.upload.path
import com.artemchep.keyguard.test.TestCryptoGenerator
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.KotlinxSerializationConverter
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.Properties
import kotlin.test.assertTrue
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

internal const val ACCOUNT_ID = "account-1"

/** Which server's cipher responses [UploadTestServer] imitates. */
internal enum class CipherResponseShape {
    /**
     * The official server: the write responses and `GET /ciphers/{id}`
     * leave `collectionIds` out; `/sync` includes it.
     */
    Bitwarden,

    /**
     * Vaultwarden: the write responses and `GET /ciphers/{id}` list only
     * the collections the user can write to; `/sync` lists all of them.
     */
    Vaultwarden,
}

/** A cipher as a write endpoint or `GET /ciphers/{id}` returns it. */
private fun CipherEntity.asCipherResponse(
    shape: CipherResponseShape,
    readOnlyCollectionIds: Set<String>,
): CipherEntity =
    when (shape) {
        CipherResponseShape.Bitwarden -> copy(collectionIds = null)
        CipherResponseShape.Vaultwarden ->
            copy(collectionIds = collectionIds.orEmpty() - readOnlyCollectionIds)
    }

/** A cipher as `/sync` returns it. */
private fun CipherEntity.asCipherSyncResponse(): CipherEntity =
    copy(collectionIds = collectionIds.orEmpty())

internal class UploadTestServer(
    var cipherResponseShape: CipherResponseShape = CipherResponseShape.Bitwarden,
) {
    val env = ServerEnv(baseUrl = BASE_URL)
    val token = "access-token"
    val requests = mutableListOf<RecordedRequest>()
    val folders = linkedMapOf<String, FolderEntity>()
    val ciphers = linkedMapOf<String, CipherEntity>()
    val collections = linkedMapOf<String, CollectionEntity>()

    /** The collections the user can only read. */
    val readOnlyCollectionIds = mutableSetOf<String>()
    val sends = linkedMapOf<String, SendEntity>()
    val uploadedCipherAttachmentBodies = linkedMapOf<String, String>()
    val uploadedSendFileBodies = linkedMapOf<String, String>()
    val uploadedSendFileNames = linkedMapOf<String, String?>()
    val deletedCipherAttachmentIds = mutableListOf<String>()
    val deletedSendIds = mutableListOf<String>()
    val renewNotFoundAttachmentIds = mutableSetOf<String>()
    val renewFailuresByAttachmentId = linkedMapOf<String, HttpStatusCode>()
    val renewFailureMessagesByAttachmentId = linkedMapOf<String, String>()
    val cipherAttachmentUploadFailuresById = linkedMapOf<String, HttpStatusCode>()
    val cipherAttachmentDeleteFailuresById = linkedMapOf<String, HttpStatusCode>()
    val cipherDeleteFailuresById = linkedMapOf<String, HttpStatusCode>()
    val sendDeleteFailuresById = linkedMapOf<String, HttpStatusCode>()

    var nextCipherAttachmentReservationMissingId: Boolean = false
    var nextCipherAttachmentReservationWithoutCipherResponse: Boolean = false
    var nextCipherAttachmentReservationWithoutRemoteAttachment: Boolean = false
    var nextCipherAttachmentReservationFailure: Pair<HttpStatusCode, String>? = null
    var nextCipherAttachmentUploadFailure: HttpStatusCode? = null
    var nextCipherAttachmentUploadFailureMessage: String = "cipher upload failed"
    var nextCipherGetFailure: HttpStatusCode? = null
    var cipherGetFailureAfterSuccessfulGets: Int? = null
    var nextCipherPutFailure: HttpStatusCode? = null
    var nextCipherUnarchiveFailure: HttpStatusCode? = null
    var nextCipherTrashFailure: HttpStatusCode? = null
    var nextCipherBulkDeleteFailure: HttpStatusCode? = null
    var cipherPutAppliesRequestBody: Boolean = false
    var nextCipherCreateResponse: CipherEntity? = null
    var nextCipherPutResponse: CipherEntity? = null
    var nextCipherGetResponse: CipherEntity? = null
    var nextSendFileReservationFailure: Pair<HttpStatusCode, String>? = null
    var nextSendFileUploadFailure: HttpStatusCode? = null
    var nextSendFileUploadFailureMessage: String = "send file upload failed"
    var nextSendGetFailure: HttpStatusCode? = null
    var nextFolderPutFailure: Pair<HttpStatusCode, String>? = null
    var corruptNextCipherGetResponse: Boolean = false
    var revisionDate: String = "rev-upload-test"
    var profile: ProfileEntity = testProfile
    var syncResponseOverride: String? = null
    var refreshedAccessToken: String = "refreshed-access-token"
    var refreshError: Pair<HttpStatusCode, String>? = null
    var beforeResponse: ((RecordedRequest) -> Unit)? = null
    var refreshedRefreshToken: String = "refresh-token-refreshed"
    val syncUnauthorizedTokens = mutableSetOf<String>()

    private var nextAttachmentIndex = 1
    private var nextCipherIndex = 1
    private var nextSendIndex = 1
    private var nextFolderIndex = 1

    val client = HttpClient(
        MockEngine { request ->
            val recorded = RecordedRequest(
                method = request.method,
                url = request.url.toString(),
                route = request.attributes.getOrNull(routeAttribute),
                authorization = request.headers[HttpHeaders.Authorization],
                cacheControl = request.headers[HttpHeaders.CacheControl],
                bodyBytes = request.body.toByteArray(),
            )
            requests += recorded
            beforeResponse?.invoke(recorded)
            handle(recorded)
        },
    ) {
        install(io.ktor.client.plugins.contentnegotiation.ContentNegotiation) {
            register(ContentType.Application.Json, KotlinxSerializationConverter(json))
        }
    }

    fun seedCipher(cipher: CipherEntity) {
        ciphers[cipher.id] = cipher
    }

    fun seedFolder(folder: FolderEntity) {
        folders[folder.id] = folder
    }

    fun seedCollection(collection: CollectionEntity) {
        collections[collection.id] = collection
    }

    fun seedSend(send: SendEntity) {
        sends[send.id] = send
    }

    fun cipherAttachmentReservation(
        cipherId: String,
        attachmentId: String,
    ): CipherAttachmentUploadEntity =
        CipherAttachmentUploadEntity(
            attachmentId = attachmentId,
            fileUploadTypeCode = SendFileUploadType.Direct.code,
            objectType = "attachment-fileUpload",
            url = "/ciphers/$cipherId/attachment/$attachmentId/data",
            cipherResponse =
                requireNotNull(ciphers[cipherId])
                    .asCipherResponse(cipherResponseShape, readOnlyCollectionIds),
        )

    private fun MockRequestHandleScope.handle(request: RecordedRequest) = when {
        request.method == HttpMethod.Get && request.path.endsWith("/accounts/profile") -> respondJson(profile)

        request.method == HttpMethod.Get && request.path == "/api/accounts/revision-date" -> respondText(revisionDate)

        request.method == HttpMethod.Get && request.path == "/api/sync" -> {
            val bearerToken = request.bearerToken()
            if (bearerToken in syncUnauthorizedTokens) {
                respondApiError(
                    status = HttpStatusCode.Unauthorized,
                    description = "access token expired",
                )
            } else {
                val override = syncResponseOverride
                if (override != null) {
                    respondText(
                        content = override,
                        contentType = ContentType.Application.Json,
                    )
                } else {
                    respondJson(
                        SyncEntity(
                            profile = profile,
                            folders = folders.values.toList(),
                            ciphers = ciphers.values.map { it.asCipherSyncResponse() },
                            collections = collections.values.toList(),
                            sends = sends.values.toList(),
                        ),
                    )
                }
            }
        }

        request.method == HttpMethod.Post &&
            request.path == "/identity/connect/token" -> {
            val error = refreshError
            if (error != null) {
                respondText(
                    content = json.encodeToString(mapOf("error" to error.second)),
                    status = error.first,
                    contentType = ContentType.Application.Json,
                )
            } else {
                respondJson(
                    ConnectTokenResponse(
                        accessToken = refreshedAccessToken,
                        accessTokenType = "Bearer",
                        accessTokenExpiresInSeconds = 3600L,
                        refreshToken = refreshedRefreshToken,
                    ),
                )
            }
        }

        request.method == HttpMethod.Put &&
            request.path == "/api/ciphers/delete" -> {
            val body = json.decodeFromString<CipherDeleteRequest>(request.body)
            body.ids.forEach { cipherId ->
                ciphers[cipherId]?.let { cipher ->
                    ciphers[cipherId] = cipher.copy(
                        revisionDate = T4,
                        deletedDate = T4,
                    )
                }
            }
            respondText("")
        }

        request.method == HttpMethod.Put &&
            request.path == "/api/ciphers/unarchive" -> {
            val failure = nextCipherUnarchiveFailure
            if (failure != null) {
                nextCipherUnarchiveFailure = null
                respondApiError(
                    status = failure,
                    description = "cipher unarchive failed",
                )
            } else {
                val body = json.decodeFromString<CipherUnarchiveRequest>(request.body)
                val unarchived = body.ids.map { cipherId ->
                    requireNotNull(ciphers[cipherId]).copy(
                        revisionDate = T4,
                        archivedDate = null,
                    ).also { ciphers[cipherId] = it }
                }
                respondJson(CipherListEntity(data = unarchived))
            }
        }

        request.method == HttpMethod.Delete &&
            request.path == "/api/ciphers/" -> {
            val failure = nextCipherBulkDeleteFailure
            if (failure != null) {
                nextCipherBulkDeleteFailure = null
                respondApiError(
                    status = failure,
                    description = "cipher bulk delete failed",
                )
            } else {
                val body = json.decodeFromString<CipherDeleteRequest>(request.body)
                body.ids.forEach(ciphers::remove)
                respondText("")
            }
        }

        request.method == HttpMethod.Post &&
            request.path == "/api/ciphers/" -> {
            val body = json.decodeFromString<CipherRequest>(request.body)
            if (body.lacksRequiredName()) {
                respondApiError(HttpStatusCode.BadRequest, "The Name field is required.")
            } else {
                val cipherId = "cipher-created-${nextCipherIndex++}"
                val cipher =
                    nextCipherCreateResponse
                        ?.also { nextCipherCreateResponse = null }
                        ?: cipherEntityFromRequest(cipherId, body)
                ciphers[cipherId] = cipher
                respondJson(cipher.asCipherResponse(cipherResponseShape, readOnlyCollectionIds))
            }
        }

        request.method == HttpMethod.Post &&
            request.path == "/api/ciphers/create" -> {
            val body = json.decodeFromString<CipherCreateRequest>(request.body)
            if (body.cipher.lacksRequiredName()) {
                respondApiError(HttpStatusCode.BadRequest, "The Name field is required.")
            } else {
                val cipherId = "cipher-created-${nextCipherIndex++}"
                val cipher =
                    nextCipherCreateResponse
                        ?.also { nextCipherCreateResponse = null }
                        ?: cipherEntityFromRequest(cipherId, body.cipher)
                            .copy(collectionIds = body.collectionIds.toList())
                ciphers[cipherId] = cipher
                respondJson(cipher.asCipherResponse(cipherResponseShape, readOnlyCollectionIds))
            }
        }

        request.method == HttpMethod.Post &&
            request.path.endsWith("/attachment/v2") -> {
            val cipherId = request.path
                .removePrefix("/api/ciphers/")
                .removeSuffix("/attachment/v2")
            val body = json.decodeFromString<CipherAttachmentCreateRequest>(request.body)
            val reservationFailure = nextCipherAttachmentReservationFailure
            if (reservationFailure != null) {
                nextCipherAttachmentReservationFailure = null
                respondApiError(
                    status = reservationFailure.first,
                    description = reservationFailure.second,
                )
            } else {
                val attachmentId = "attachment-created-${nextAttachmentIndex++}"
                if (nextCipherAttachmentReservationWithoutRemoteAttachment) {
                    nextCipherAttachmentReservationWithoutRemoteAttachment = false
                } else {
                    upsertCipherAttachment(
                        cipherId = cipherId,
                        attachment = testAttachmentEntity(
                            id = attachmentId,
                            fileName = body.fileName,
                            key = body.key,
                            size = body.fileSize,
                        ),
                    )
                }
                respondJson(
                    cipherAttachmentReservation(cipherId, attachmentId).copy(
                        attachmentId =
                            if (nextCipherAttachmentReservationMissingId) {
                                nextCipherAttachmentReservationMissingId = false
                                null
                            } else {
                                attachmentId
                            },
                        cipherResponse =
                            if (nextCipherAttachmentReservationWithoutCipherResponse) {
                                nextCipherAttachmentReservationWithoutCipherResponse = false
                                null
                            } else {
                                cipherAttachmentReservation(cipherId, attachmentId).cipherResponse
                            },
                    ),
                )
            }
        }

        request.method == HttpMethod.Get &&
            request.path.endsWith("/renew") -> {
            val (cipherId, attachmentId) = parseCipherAttachmentPath(
                request.path.removeSuffix("/renew"),
            )
            if (attachmentId in renewNotFoundAttachmentIds) {
                renewNotFoundAttachmentIds -= attachmentId
                respondText(
                    content = """{"error":{"description":"attachment reservation not found"}}""",
                    status = HttpStatusCode.NotFound,
                    contentType = ContentType.Application.Json,
                )
            } else if (attachmentId in renewFailuresByAttachmentId) {
                val status = requireNotNull(renewFailuresByAttachmentId.remove(attachmentId))
                respondApiError(
                    status = status,
                    description = renewFailureMessagesByAttachmentId.remove(attachmentId)
                        ?: "attachment renew failed",
                )
            } else {
                respondJson(cipherAttachmentReservation(cipherId, attachmentId))
            }
        }

        request.method == HttpMethod.Post &&
            request.path.contains("/attachment/") &&
            request.path.endsWith("/data") -> {
            val (_, attachmentId) = parseCipherAttachmentDataPath(request.path)
            val failure = cipherAttachmentUploadFailuresById.remove(attachmentId)
                ?: nextCipherAttachmentUploadFailure
            if (failure != null) {
                nextCipherAttachmentUploadFailure = null
                respondApiError(
                    status = failure,
                    description = nextCipherAttachmentUploadFailureMessage,
                )
            } else {
                uploadedCipherAttachmentBodies[attachmentId] = request.body
                respondText("")
            }
        }

        request.method == HttpMethod.Put &&
            request.path.startsWith("/api/ciphers/") &&
            request.path.endsWith("/restore") -> {
            val cipherId = request.path
                .removePrefix("/api/ciphers/")
                .removeSuffix("/restore")
            val restored = requireNotNull(ciphers[cipherId]).copy(
                revisionDate = T4,
                deletedDate = null,
            )
            ciphers[cipherId] = restored
            respondJson(restored.asCipherResponse(cipherResponseShape, readOnlyCollectionIds))
        }

        request.method == HttpMethod.Put &&
            request.path.startsWith("/api/ciphers/") &&
            request.path.endsWith("/delete") -> {
            val failure = nextCipherTrashFailure
            if (failure != null) {
                nextCipherTrashFailure = null
                respondText(
                    content = "",
                    status = failure,
                )
            } else {
                val cipherId = request.path
                    .removePrefix("/api/ciphers/")
                    .removeSuffix("/delete")
                ciphers[cipherId] = requireNotNull(ciphers[cipherId]).copy(
                    revisionDate = T4,
                    deletedDate = T4,
                )
                respondText("")
            }
        }

        request.method == HttpMethod.Put &&
            request.path.startsWith("/api/ciphers/") -> {
            val body = json.decodeFromString<CipherRequest>(request.body)
            val failure = nextCipherPutFailure
            if (body.lacksRequiredName()) {
                respondApiError(HttpStatusCode.BadRequest, "The Name field is required.")
            } else if (failure != null) {
                nextCipherPutFailure = null
                respondText(
                    content = """{"error":{"description":"cipher update failed"}}""",
                    status = failure,
                    contentType = ContentType.Application.Json,
                )
            } else {
                val cipherId = request.path.removePrefix("/api/ciphers/")
                val updated =
                    nextCipherPutResponse
                        ?.also { nextCipherPutResponse = null }
                        ?: if (cipherPutAppliesRequestBody) {
                        cipherEntityFromRequest(cipherId, body)
                    } else {
                        requireNotNull(ciphers[cipherId]).copy(
                            revisionDate = T4,
                            deletedDate = null,
                        )
                    }
                ciphers[cipherId] = updated
                respondJson(updated.asCipherResponse(cipherResponseShape, readOnlyCollectionIds))
            }
        }

        request.method == HttpMethod.Delete &&
            request.path.startsWith("/api/ciphers/") &&
            !request.path.contains("/attachment/") -> {
            val cipherId = request.path.removePrefix("/api/ciphers/")
            val failure = cipherDeleteFailuresById.remove(cipherId)
            if (failure != null) {
                respondApiError(
                    status = failure,
                    description = "cipher delete failed",
                )
            } else {
                ciphers.remove(cipherId)
                respondText("")
            }
        }

        request.method == HttpMethod.Delete &&
            request.path.contains("/attachment/") -> {
            val (cipherId, attachmentId) = parseCipherAttachmentPath(request.path)
            deletedCipherAttachmentIds += attachmentId
            val failure = cipherAttachmentDeleteFailuresById.remove(attachmentId)
            if (failure != null) {
                respondText(
                    content = """{"error":{"description":"cipher attachment delete failed"}}""",
                    status = failure,
                    contentType = ContentType.Application.Json,
                )
            } else {
            ciphers[cipherId] =
                requireNotNull(ciphers[cipherId]).copy(
                    attachments = ciphers.getValue(cipherId).attachments.orEmpty()
                        .filterNot { it.id == attachmentId },
                )
            respondText("")
            }
        }

        request.method == HttpMethod.Get &&
            request.path.startsWith("/api/ciphers/") -> {
            val cipherId = request.path.removePrefix("/api/ciphers/")
            val delayedFailure = cipherGetFailureAfterSuccessfulGets
            val failure =
                if (delayedFailure != null) {
                    if (delayedFailure <= 0) {
                        cipherGetFailureAfterSuccessfulGets = null
                        nextCipherGetFailure
                    } else {
                        cipherGetFailureAfterSuccessfulGets = delayedFailure - 1
                        null
                    }
                } else {
                    nextCipherGetFailure
                }
            if (failure != null) {
                nextCipherGetFailure = null
                respondText(
                    content = """{"error":{"description":"cipher get failed"}}""",
                    status = failure,
                    contentType = ContentType.Application.Json,
                )
            } else {
                val stored =
                    nextCipherGetResponse
                        ?.also {
                            nextCipherGetResponse = null
                            ciphers[cipherId] = it
                        }
                        ?: requireNotNull(ciphers[cipherId])
                val cipher = stored.asCipherResponse(cipherResponseShape, readOnlyCollectionIds)
                if (corruptNextCipherGetResponse) {
                    corruptNextCipherGetResponse = false
                    respondJson(cipher.copy(name = "not an encrypted cipher name"))
                } else {
                    respondJson(cipher)
                }
            }
        }

        request.method == HttpMethod.Post &&
            request.path == "/api/sends/file/v2" -> {
            val body = json.decodeFromString<SendRequest>(request.body)
            val reservationFailure = nextSendFileReservationFailure
            if (reservationFailure != null) {
                nextSendFileReservationFailure = null
                respondApiError(
                    status = reservationFailure.first,
                    description = reservationFailure.second,
                )
            } else {
                val sendId = "send-created-${nextSendIndex++}"
                val fileId = "file-created-1"
                val send = testSendEntity(
                    id = sendId,
                    key = requireNotNull(body.key),
                    name = body.name,
                    notes = body.notes,
                    file = testSendFileEntity(
                        id = fileId,
                        fileName = requireNotNull(body.file?.fileName),
                        size = requireNotNull(body.fileLength),
                    ),
                )
                sends[sendId] = send
                respondJson(
                    SendFileUploadEntity(
                        fileUploadTypeCode = SendFileUploadType.Direct.code,
                        objectType = "send-fileUpload",
                        url = "/sends/$sendId/file/$fileId",
                        sendResponse = send,
                    ),
                )
            }
        }

        request.method == HttpMethod.Put &&
            request.path.startsWith("/api/sends/") -> {
            val sendId = request.path.removePrefix("/api/sends/")
            val body = json.decodeFromString<SendRequest>(request.body)
            val existing = requireNotNull(sends[sendId])
            val file = existing.file
            val updated = existing.copy(
                name = body.name,
                notes = body.notes,
                file = file,
                revisionDate = T4,
            )
            sends[sendId] = updated
            respondJson(updated)
        }

        request.method == HttpMethod.Get &&
            request.path.contains("/file/") -> {
            val (sendId, fileId) = parseSendFilePath(request.path)
            respondJson(
                SendFileUploadEntity(
                    fileUploadTypeCode = SendFileUploadType.Direct.code,
                    objectType = "send-fileUpload",
                    url = "/sends/$sendId/file/$fileId",
                    sendResponse = requireNotNull(sends[sendId]),
                ),
            )
        }

        request.method == HttpMethod.Post &&
            request.path.contains("/file/") -> {
            val (sendId, fileId) = parseSendFilePath(request.path)
            val failure = nextSendFileUploadFailure
            if (failure != null) {
                nextSendFileUploadFailure = null
                respondApiError(
                    status = failure,
                    description = nextSendFileUploadFailureMessage,
                )
            } else {
                val uploadedFileName = request.body.extractMultipartFilename()
                uploadedSendFileNames[fileId] = uploadedFileName
                val expectedFileName = sends[sendId]?.file?.fileName
                if (expectedFileName != null && uploadedFileName != expectedFileName) {
                    respondApiError(
                        status = HttpStatusCode.BadRequest,
                        description = "Send file name does not match.",
                    )
                } else {
                    uploadedSendFileBodies[fileId] = request.body
                    respondText("")
                }
            }
        }

        request.method == HttpMethod.Delete &&
            request.path.startsWith("/api/sends/") -> {
            val sendId = request.path.removePrefix("/api/sends/")
            deletedSendIds += sendId
            val failure = sendDeleteFailuresById.remove(sendId)
            if (failure != null) {
                respondText(
                    content = """{"error":{"description":"send delete failed"}}""",
                    status = failure,
                    contentType = ContentType.Application.Json,
                )
            } else {
                sends.remove(sendId)
                respondText("")
            }
        }

        request.method == HttpMethod.Get &&
            request.path.startsWith("/api/sends/") -> {
            val sendId = request.path.removePrefix("/api/sends/")
            val failure = nextSendGetFailure
            if (failure != null) {
                nextSendGetFailure = null
                respondText(
                    content = """{"error":{"description":"send not found"}}""",
                    status = failure,
                    contentType = ContentType.Application.Json,
                )
            } else {
                respondJson(requireNotNull(sends[sendId]))
            }
        }

        request.method == HttpMethod.Post &&
            request.path == "/api/folders/" -> {
            val body = json.decodeFromString<FolderRequest>(request.body)
            val folder = FolderEntity(
                id = "folder-created-${nextFolderIndex++}",
                name = body.name,
                revisionDate = T4,
            )
            folders[folder.id] = folder
            respondJson(folder)
        }

        request.method == HttpMethod.Put &&
            request.path.startsWith("/api/folders/") -> {
            val failure = nextFolderPutFailure
            if (failure != null) {
                nextFolderPutFailure = null
                respondApiError(
                    status = failure.first,
                    description = failure.second,
                )
            } else {
                val folderId = request.path.removePrefix("/api/folders/")
                val body = json.decodeFromString<FolderRequest>(request.body)
                val updated = requireNotNull(folders[folderId]).copy(
                    name = body.name,
                    revisionDate = T4,
                )
                folders[folderId] = updated
                respondJson(updated)
            }
        }

        request.method == HttpMethod.Delete &&
            request.path.startsWith("/api/folders/") -> {
            folders.remove(request.path.removePrefix("/api/folders/"))
            respondText("")
        }

        else -> respondText(
            content = """{"error":{"description":"not found: ${request.method.value} ${request.path}"}}""",
            status = HttpStatusCode.NotFound,
        )
    }

    private fun MockRequestHandleScope.respondApiError(
        status: HttpStatusCode,
        description: String,
    ) = respondText(
        content = json.encodeToString(mapOf("object" to "error", "message" to description)),
        status = status,
        contentType = ContentType.Application.Json,
    )

    private fun upsertCipherAttachment(
        cipherId: String,
        attachment: AttachmentEntity,
    ) {
        val cipher = requireNotNull(ciphers[cipherId])
        ciphers[cipherId] = cipher.copy(
            revisionDate = T4,
            attachments = cipher.attachments
                .orEmpty()
                .filterNot { it.id == attachment.id } + attachment,
        )
    }

    private fun cipherEntityFromRequest(
        cipherId: String,
        request: CipherRequest,
    ) = CipherEntity(
        id = cipherId,
        organizationId = request.organizationId,
        folderId = request.folderId,
        key = request.key,
        favorite = request.favorite,
        revisionDate = T4,
        type = request.type,
        name = request.name,
        notes = request.notes,
        login = request.login?.let { login ->
            LoginEntity(
                uris = login.uris.map { uri ->
                    LoginUriEntity(
                        uri = uri.uri,
                        uriChecksum = uri.uriChecksum,
                        match = uri.match,
                    )
                },
                username = login.username,
                password = login.password,
                passwordRevisionDate = login.passwordRevisionDate,
                totp = login.totp,
            )
        },
        bankAccount = request.bankAccount?.toEntity(),
        driversLicense = request.driversLicense?.toEntity(),
        passport = request.passport?.toEntity(),
        fields = request.fields?.map { field ->
            FieldEntity(
                type = field.type,
                name = field.name,
                value = field.value,
                linkedId = field.linkedId,
            )
        },
        attachments = emptyList(),
        passwordHistory = request.passwordHistory?.map { history ->
            PasswordHistoryEntity(
                password = history.password,
                lastUsedDate = history.lastUsedDate,
            )
        },
        collectionIds = emptyList(),
        archivedDate = request.archivedDate,
        reprompt = request.reprompt,
        // The server returns the sealed document of an item as it got it.
        data = request.data?.let(::cipherDataOf),
    )

    private inline fun <reified T : Any> MockRequestHandleScope.respondJson(body: T) =
        respondText(
            content = json.encodeToString(body),
            contentType = ContentType.Application.Json,
        )

    private fun MockRequestHandleScope.respondText(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
        contentType: ContentType = ContentType.Text.Plain,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, contentType.toString()),
    )

    class RecordedRequest(
        val method: HttpMethod,
        val url: String,
        val route: String?,
        val authorization: String?,
        val cacheControl: String?,
        val bodyBytes: ByteArray,
    ) {
        val body: String get() = bodyBytes.decodeToString()

        val path: String
            get() = url.substringAfter(BASE_URL, url).substringBefore('?')

        fun bearerToken(): String? = authorization?.removePrefix("Bearer ")
    }

    companion object {
        const val BASE_URL = "https://vault.example.com"

        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            isLenient = true
        }

        private val testProfile = ProfileEntity(
            culture = "en-US",
            email = "user@example.com",
            emailVerified = true,
            id = "profile-1",
            key = "profile-key",
            privateKey = "profile-private-key",
            obj = "profile",
            organizations = emptyList(),
            premium = true,
            securityStamp = "security-stamp-1",
            twoFactorEnabled = false,
        )
    }
}

internal class UploadTestPendingUploadCoordinator(
    uploaded: Set<PendingUploadFile> = emptySet(),
    private val isUploadedFailure: Throwable? = null,
) : PendingUploadCoordinator by FailingPendingUploadCoordinator {
    override suspend fun content(
        upload: PendingUploadFile,
        scope: PendingUploadScope,
    ): PendingUploadContent = AbsolutePendingUploadLocations.content(upload, scope)

    private val uploadedPaths = uploaded.mapTo(mutableSetOf()) { it.path }
    val markUploadedCalls = mutableListOf<PendingUploadFile>()
    val deleteCalls = mutableListOf<PendingUploadFile>()

    override suspend fun delete(pendingUpload: PendingUploadFile) {
        uploadedPaths -= pendingUpload.path
        deleteCalls += pendingUpload
    }

    override suspend fun markUploaded(pendingUpload: PendingUploadFile) {
        uploadedPaths += pendingUpload.path
        markUploadedCalls += pendingUpload
    }

    override suspend fun clearUploadMarker(pendingUpload: PendingUploadFile) {
        uploadedPaths -= pendingUpload.path
    }

    override suspend fun isUploaded(pendingUpload: PendingUploadFile): Boolean {
        isUploadedFailure?.let { throw it }
        return pendingUpload.path in uploadedPaths
    }

    override suspend fun sweepOrphans(
        scope: PendingUploadScope,
        references: Set<PendingUploadRef>,
        olderThan: Instant,
    ) = Unit

    override suspend fun <T> persist(
        createdPendingUploads: Collection<PendingUploadFile>,
        removedPendingUploads: Collection<PendingUploadFile>,
        block: suspend () -> T,
    ): T = block()
}

internal fun UploadTestServer.assertUploadedBytes(route: String, ciphertext: ByteArray) {
    val multipart = requests.single { it.route == route }.bodyBytes
    assertTrue(Collections.indexOfSubList(multipart.asList(), ciphertext.asList()) >= 0)
}

internal suspend fun OutgoingContent.asText(): String = toByteArray().decodeToString()

private fun String.extractMultipartFilename(): String? {
    val disposition = lineSequence()
        .firstOrNull { it.startsWith("Content-Disposition: ") }
        ?.removePrefix("Content-Disposition: ")
        ?: return null
    return ContentDisposition
        .parse(disposition)
        .parameter(ContentDisposition.Parameters.FileName)
}

internal inline fun withTempUploadFile(
    content: String,
    block: (File, PendingUploadFile) -> Unit,
) {
    val file = Files.createTempFile("keyguard-sync-v2-upload", ".bin").toFile()
    try {
        file.writeText(content)
        block(
            file,
            PendingUploadFile(
                ref = PendingUploadRef(file.absolutePath),
                plainSize = content.length.toLong(),
                encryptedSize = file.length(),
            ),
        )
    } finally {
        file.delete()
    }
}

internal fun testCipher(
    localId: String,
    remoteId: String,
    localRevisionDate: Instant,
    remoteRevisionDate: Instant,
    attachments: List<BitwardenCipher.Attachment>,
    remoteEntity: BitwardenCipher? = null,
) = BitwardenCipher(
    accountId = ACCOUNT_ID,
    cipherId = localId,
    revisionDate = localRevisionDate,
    service = BitwardenService(
        remote = BitwardenService.Remote(
            id = remoteId,
            revisionDate = remoteRevisionDate,
            deletedDate = null,
        ),
        version = BitwardenService.VERSION,
    ),
    remoteEntity = remoteEntity,
    keyBase64 = "cipher-key",
    name = "Cipher",
    notes = "",
    favorite = false,
    attachments = attachments,
    reprompt = BitwardenCipher.RepromptType.None,
    type = BitwardenCipher.Type.SecureNote,
    secureNote = BitwardenCipher.SecureNote(),
)

/** A bank account with every member, numbers with leading zeros included. */
internal val TEST_BANK_ACCOUNT = BitwardenCipher.BankAccount(
    bankName = "Fixture Savings Bank",
    nameOnAccount = "Fixture Holder",
    accountType = "checking",
    accountNumber = "0001234567",
    routingNumber = "110000000",
    branchNumber = "0007",
    pin = "0042",
    swiftCode = "FIXTGB2LXXX",
    iban = "GB82WEST12345698765432",
    bankContactPhone = "+1 555 0199",
)

/** A driver's license with every member, a number with leading zeros included. */
internal val TEST_DRIVERS_LICENSE = BitwardenCipher.DriversLicense(
    firstName = "Fixture",
    middleName = "Middle",
    lastName = "Holder",
    dateOfBirth = "1990-02-03",
    licenseNumber = "0012345",
    issuingCountry = "NL",
    issuingState = "Noord-Holland",
    issueDate = "2021-04-05",
    expirationDate = "2031-04-05",
    issuingAuthority = "Fixture Licensing Office",
    licenseClass = "B",
)

/** A passport with every member, numbers with leading zeros included. */
internal val TEST_PASSPORT = BitwardenCipher.Passport(
    surname = "Holder",
    givenName = "Fixture",
    dateOfBirth = "1988-07-09",
    sex = "X",
    birthPlace = "Fixture City",
    nationality = "Dutch",
    issuingCountry = "NL",
    passportNumber = "0F1234567",
    passportType = "P",
    nationalIdentificationNumber = "000123456",
    issuingAuthority = "Fixture Passport Office",
    issueDate = "2022-06-07",
    expirationDate = "2032-06-07",
)

internal fun testCipherEntity(
    id: String,
    attachments: List<AttachmentEntity> = emptyList(),
) = CipherEntity(
    id = id,
    revisionDate = T0,
    type = CipherTypeEntity.SecureNote,
    name = "Cipher",
    notes = "",
    attachments = attachments,
)

internal fun BitwardenCipher.toEncryptedCipherEntity(
    crypto: BitwardenAccountCrypto,
    base64Service: Base64Service,
): CipherEntity {
    val ownerKey = crypto.keyring.keyFor(organizationId)
    val itemKey = keyBase64
        ?.let { BitwardenSymmetricKey.of(base64Service.decode(it)) }
        ?: ownerKey
    val encrypted = encrypt(
        item = crypto.encryptor(itemKey),
        global = crypto.encryptor(ownerKey),
    )
    return CipherEntity(
        id = requireNotNull(encrypted.service.remote?.id),
        organizationId = encrypted.organizationId,
        collectionIds = encrypted.collectionIds.toList(),
        revisionDate = encrypted.service.remote.revisionDate,
        type = CipherTypeEntity.of(encrypted.type),
        key = encrypted.keyBase64,
        name = encrypted.name,
        notes = encrypted.notes,
        favorite = encrypted.favorite,
        login = encrypted.login?.let { login ->
            LoginEntity(
                uris = login.uris.map { uri ->
                    LoginUriEntity(
                        uri = uri.uri,
                        uriChecksum = uri.uriChecksumBase64,
                        match = uri.match?.let(UriMatchTypeEntity::of),
                    )
                },
                username = login.username,
                password = login.password,
                passwordRevisionDate = login.passwordRevisionDate,
                totp = login.totp,
            )
        },
        bankAccount = encrypted.bankAccount?.let { BankAccountRequest.of(it).toEntity() },
        driversLicense = encrypted.driversLicense?.let { DriversLicenseRequest.of(it).toEntity() },
        passport = encrypted.passport?.let { PassportRequest.of(it).toEntity() },
        fields = encrypted.fields.map { field ->
            FieldEntity(
                type = FieldTypeEntity.of(field.type),
                name = field.name,
                value = field.value,
                linkedId = field.linkedId?.let(LinkedIdTypeEntity::of),
            )
        },
        attachments =
            encrypted.attachments
                .filterIsInstance<BitwardenCipher.Attachment.Remote>()
                .map {
                    AttachmentEntity(
                        id = it.id,
                        url = it.url,
                        fileName = it.fileName,
                        key = requireNotNull(it.keyBase64),
                        size = it.size.toString(),
                        sizeName = "${it.size} B",
                    )
                },
        deletedDate = encrypted.deletedDate,
        passwordHistory = encrypted.passwordHistory.map { history ->
            PasswordHistoryEntity(
                password = history.password,
                lastUsedDate = history.lastUsedDate,
            )
        },
        archivedDate = encrypted.archivedDate,
    )
}

internal fun testAttachmentEntity(
    id: String,
    fileName: String = "cipher.bin",
    key: String = "attachment-key",
    size: Long,
) = AttachmentEntity(
    id = id,
    url = "https://vault.example.com/attachments/$id",
    fileName = fileName,
    key = key,
    size = size.toString(),
    sizeName = "$size B",
)

internal fun AttachmentEntity.toLocalRemoteAttachment() =
    BitwardenCipher.Attachment.Remote(
        id = id,
        url = url,
        fileName = fileName,
        keyBase64 = key,
        size = size.toLong(),
    )

internal fun testSend(
    localId: String,
    remoteId: String?,
    localRevisionDate: Instant,
    remoteRevisionDate: Instant?,
    file: BitwardenSend.File,
) = BitwardenSend(
    accountId = ACCOUNT_ID,
    sendId = localId,
    accessId = "access-$localId",
    revisionDate = localRevisionDate,
    createdDate = T0,
    deletedDate = T4,
    service = BitwardenService(
        remote = remoteId?.let {
            BitwardenService.Remote(
                id = it,
                revisionDate = requireNotNull(remoteRevisionDate),
                deletedDate = null,
            )
        },
        version = BitwardenService.VERSION,
    ),
    authType = BitwardenSend.AuthType.None,
    keyBase64 = "send-key",
    name = "Send",
    notes = "File send",
    accessCount = 0,
    type = BitwardenSend.Type.File,
    file = file,
)

internal fun testSendFile(
    id: String,
    fileName: String = "send.bin",
    pendingUpload: PendingUploadFile,
) = BitwardenSend.File(
    id = id,
    fileName = fileName,
    size = pendingUpload.encryptedSize,
    pendingUpload = pendingUpload,
)

internal fun testSendEntity(
    id: String,
    key: String = "send-key",
    name: String = "Send",
    notes: String? = "File send",
    file: SendFileEntity?,
) = SendEntity(
    id = id,
    accessId = "access-$id",
    key = key,
    type = SendTypeEntity.File,
    name = name,
    notes = notes,
    file = file,
    accessCount = 0,
    revisionDate = T0,
    deletionDate = T4,
    disabled = false,
)

internal fun testSendFileEntity(
    id: String,
    fileName: String = "send.bin",
    size: Long,
) = SendFileEntity(
    id = id,
    fileName = fileName,
    size = size.toString(),
    sizeName = "$size B",
)

internal fun createUploadTestDatabase(
    cipherDataAdapter: ColumnAdapter<BitwardenCipher, String>? = null,
): Database {
    val driver = JdbcSqliteDriver(
        url = JdbcSqliteDriver.IN_MEMORY,
        properties = Properties().apply {
            setProperty("foreign_keys", "true")
        },
    )
    Database.Schema.create(driver)
    return createUploadTestDatabase(
        driver = driver,
        cipherDataAdapter = cipherDataAdapter,
    )
}

private val attachmentOfflineTestAdapter = AttachmentOffline.Adapter(
    keptByAdapter = EnumCodeToStringAdapter(AttachmentOfflineKeptBy::of) { it.code },
    createdAtAdapter = InstantToLongAdapter,
    cachedAtAdapter = InstantToLongAdapter,
)

private val cliAgentUsageHistoryTestAdapter = CliAgentUsageHistory.Adapter(
    clientAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryClient::of) { it.code },
    requestAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryRequestType::of) { it.code },
    responseAdapter = EnumCodeToLongAdapter(CliAgentUsageHistoryResponseType::of) { it.code },
    createdAtAdapter = InstantToLongAdapter,
)

internal fun createUploadTestDatabase(
    driver: SqlDriver,
    cipherDataAdapter: ColumnAdapter<BitwardenCipher, String>? = null,
): Database {
    val json = UploadTestServer.json
    return Database(
        driver = driver,
        barcodeUsageHistoryAdapter = BarcodeUsageHistory.Adapter(InstantToLongAdapter),
        cipherUsageHistoryAdapter = CipherUsageHistory.Adapter(InstantToLongAdapter),
        sshUsageHistoryAdapter = SshUsageHistory.Adapter(
            requestAdapter = EnumCodeToLongAdapter(SshUsageHistoryRequestType::of) { it.code },
            responseAdapter = EnumCodeToLongAdapter(SshUsageHistoryResponseType::of) { it.code },
            createdAtAdapter = InstantToLongAdapter,
        ),
        gpgUsageHistoryAdapter = GpgUsageHistory.Adapter(
            requestAdapter = EnumCodeToLongAdapter(GpgUsageHistoryRequestType::of) { it.code },
            responseAdapter = EnumCodeToLongAdapter(GpgUsageHistoryResponseType::of) { it.code },
            createdAtAdapter = InstantToLongAdapter,
        ),
        cliAgentUsageHistoryAdapter = cliAgentUsageHistoryTestAdapter,
        gpgKeyserverStateAdapter = GpgKeyserverState.Adapter(
            verificationStatusAdapter = EnumCodeToLongAdapter(GpgKeyserverVerificationStatus::of) { it.code },
            publicationStatusAdapter = EnumCodeToLongAdapter(GpgKeyserverVerificationStatus::of) { it.code },
            lastCheckedAtAdapter = InstantToLongAdapter,
            lastRefreshedAtAdapter = InstantToLongAdapter,
        ),
        cipherFilterAdapter = CipherFilter.Adapter(
            updatedAtAdapter = InstantToLongAdapter,
            createdAtAdapter = InstantToLongAdapter,
        ),
        generatorHistoryAdapter = GeneratorHistory.Adapter(InstantToLongAdapter),
        generatorWordlistAdapter = GeneratorWordlist.Adapter(InstantToLongAdapter),
        generatorEmailRelayAdapter = GeneratorEmailRelay.Adapter(InstantToLongAdapter),
        urlBlockAdapter = UrlBlock.Adapter(InstantToLongAdapter),
        urlOverrideAdapter = UrlOverride.Adapter(InstantToLongAdapter),
        cipherAdapter = Cipher.Adapter(
            updatedAtAdapter = InstantToLongAdapter,
            data_Adapter = cipherDataAdapter ?: ObjectToStringAdapter<BitwardenCipher>(json),
        ),
        sendAdapter = DbSend.Adapter(ObjectToStringAdapter<BitwardenSend>(json)),
        collectionAdapter = DbCollection.Adapter(ObjectToStringAdapter<BitwardenCollection>(json)),
        equivalentDomainsAdapter = EquivalentDomains.Adapter(ObjectToStringAdapter<BitwardenEquivalentDomain>(json)),
        folderAdapter = Folder.Adapter(ObjectToStringAdapter<BitwardenFolder>(json)),
        metaAdapter = Meta.Adapter(ObjectToStringAdapter<BitwardenMeta>(json)),
        organizationAdapter = Organization.Adapter(ObjectToStringAdapter<BitwardenOrganization>(json)),
        profileAdapter = Profile.Adapter(ObjectToStringAdapter<BitwardenProfile>(json)),
        accountAdapter = Account.Adapter(ObjectToStringAdapter<ServiceToken>(json)),
        passwordBreachAdapter = PasswordBreach.Adapter(
            updatedAtAdapter = InstantToLongAdapter,
        ),
        accountBreachAdapter = AccountBreach.Adapter(
            updatedAtAdapter = InstantToLongAdapter,
            data_Adapter = ObjectToStringAdapter<HibpBreachGroup>(json),
        ),
        watchtowerThreatAdapter = WatchtowerThreat.Adapter(InstantToLongAdapter),
        privilegedAppAdapter = PrivilegedApp.Adapter(
            createdAtAdapter = InstantToLongAdapter,
        ),
        attachmentOfflineAdapter = attachmentOfflineTestAdapter,
    )
}

internal fun Database.insertUploadTestAccount(accountId: String = ACCOUNT_ID) {
    val account = BitwardenToken(
        id = accountId,
        key = BitwardenToken.Key(
            masterKeyBase64 = "",
            passwordKeyBase64 = "",
            encryptionKeyBase64 = "",
            macKeyBase64 = "",
        ),
        user = BitwardenToken.User(email = "user@example.com"),
        env = BitwardenToken.Environment(),
    )
    accountQueries.insert(accountId = account.id, data = account)
}

internal fun parseCipherAttachmentPath(path: String): Pair<String, String> {
    val parts = path.removePrefix("/api/ciphers/").split("/")
    return parts[0] to parts[2]
}

internal fun parseCipherAttachmentDataPath(path: String): Pair<String, String> {
    val parts = path.removePrefix("/api/ciphers/").split("/")
    return parts[0] to parts[2]
}

internal fun parseSendFilePath(path: String): Pair<String, String> {
    val parts = path.removePrefix("/api/sends/").split("/")
    return parts[0] to parts[2]
}

internal fun createUploadTestCrypto(
    cryptoGenerator: CryptoGeneratorJvm,
    base64Service: Base64ServiceJvm,
    organizationKeys: Map<String, ByteArray> = emptyMap(),
) = BitwardenAccountCrypto(
    codec = EncStringCodec(
        cipherEncryptor = CipherEncryptorImpl(
            cryptoGenerator = cryptoGenerator,
            base64Service = base64Service,
        ),
        base64Service = base64Service,
    ),
    keyring = BitwardenKeyring(
        userKey = BitwardenSymmetricKey.of(ByteArray(64) { index -> (index + 11).toByte() }),
        privateKey = AsymmetricCryptoKey(ByteArray(1)),
        organizationKeys = organizationKeys.mapValues { (_, key) -> BitwardenSymmetricKey.of(key) },
        securityVersion = null,
    ),
)

/** Reads the data of a cipher as the official server sends it: one string of JSON. */
internal fun cipherDataOf(data: String) =
    UploadTestServer.json.decodeFromJsonElement(CipherDataSerializer, JsonPrimitive(data))

internal fun createUploadTestUserAndProfile(
    server: UploadTestServer,
    cipherEncryptor: CipherEncryptor,
    base64Service: Base64ServiceJvm,
): Pair<BitwardenToken, ProfileEntity> {
    val encKey = ByteArray(32) { index -> (index + 41).toByte() }
    val macKey = ByteArray(32) { index -> (index + 73).toByte() }
    val profileKey = ByteArray(64) { index -> (index + 101).toByte() }
    val privateKey = ByteArray(1)
    val authKey = SymmetricCryptoKey2(encKey + macKey)
    val profileSymmetricKey = SymmetricCryptoKey2(profileKey)
    val profileKeyCipherText =
        cipherEncryptor.encode2(
            cipherType = CipherEncryptor.Type.AesCbc256_HmacSha256_B64,
            plainText = profileKey,
            symmetricCryptoKey = authKey,
            asymmetricCryptoKey = null,
        )
    val privateKeyCipherText =
        cipherEncryptor.encode2(
            cipherType = CipherEncryptor.Type.AesCbc256_HmacSha256_B64,
            plainText = privateKey,
            symmetricCryptoKey = profileSymmetricKey,
            asymmetricCryptoKey = null,
        )
    val user =
        BitwardenToken(
            id = ACCOUNT_ID,
            key =
                BitwardenToken.Key(
                    masterKeyBase64 = "",
                    passwordKeyBase64 = "",
                    encryptionKeyBase64 = base64Service.encodeToString(encKey),
                    macKeyBase64 = base64Service.encodeToString(macKey),
                ),
            token =
                BitwardenToken.Token(
                    refreshToken = "refresh-token",
                    accessToken = server.token,
                    expirationDate = Instant.parse("2099-01-01T00:00:00Z"),
                ),
            user = BitwardenToken.User(email = "user@example.com"),
            env = BitwardenToken.Environment.of(server.env),
        )
    val profile =
        ProfileEntity(
            culture = "en-US",
            email = "user@example.com",
            emailVerified = true,
            id = "profile-1",
            key = profileKeyCipherText,
            privateKey = privateKeyCipherText,
            obj = "profile",
            organizations = emptyList(),
            premium = true,
            securityStamp = "security-stamp-1",
            twoFactorEnabled = false,
            name = "Test User",
        )
    return user to profile
}

internal class UploadTestVaultDatabaseManager(
    private val database: Database,
) : VaultDatabaseManager {
    override fun get() = io(database)

    override fun <T> mutate(
        tag: String,
        block: suspend (Database) -> T,
    ) = ioEffect {
        block(database)
    }

    override fun changePassword(newMasterKey: MasterKey) = io(Unit)
}

internal object UploadTestWatchdog : Watchdog {
    override fun <T> track(
        accountIdSet: Set<AccountId>,
        accountTask: AccountTask,
        io: suspend () -> T,
    ) = io
}

internal object UploadTestPasswordStrength : GetPasswordStrength {
    override fun invoke(password: String) = io(
        PasswordStrength(
            crackTimeSeconds = 1_000_000L,
            version = 1L,
        ),
    )
}

internal object UploadTestUnusedFileService : FileService {
    override fun exists(uri: String): Boolean = error("Not used by this test")

    override fun readFromFile(uri: String): Source = error("Not used by this test")

    override fun writeToFile(uri: String): Sink = error("Not used by this test")

    override fun delete(uri: String): Boolean = error("Not used by this test")
}

internal object UploadTestMarkBackupAsDirty : MarkBackupAsDirty {
    override fun invoke(): IO<BackupStatus> = io(
        BackupStatus(
            changeGeneration = 1L,
        ),
    )
}

internal object UploadTestCryptoGenerator : TestCryptoGenerator() {
    override fun seed(length: Int): ByteArray = "generated-key".encodeToByteArray()

    override fun uuid(): String = "generated-uuid"

    override fun random(): Int = 4

    override fun random(range: IntRange): Int = range.first
}

/** What the server answers for the bank account of a cipher it was sent. */
private fun BankAccountRequest.toEntity() = BankAccountEntity(
    bankName = bankName,
    nameOnAccount = nameOnAccount,
    accountType = accountType,
    accountNumber = accountNumber,
    routingNumber = routingNumber,
    branchNumber = branchNumber,
    pin = pin,
    swiftCode = swiftCode,
    iban = iban,
    bankContactPhone = bankContactPhone,
)

/** What the server answers for the driver's license of a cipher it was sent. */
private fun DriversLicenseRequest.toEntity() = DriversLicenseEntity(
    firstName = firstName,
    middleName = middleName,
    lastName = lastName,
    dateOfBirth = dateOfBirth,
    licenseNumber = licenseNumber,
    issuingCountry = issuingCountry,
    issuingState = issuingState,
    issueDate = issueDate,
    expirationDate = expirationDate,
    issuingAuthority = issuingAuthority,
    licenseClass = licenseClass,
)

/** What the server answers for the passport of a cipher it was sent. */
private fun PassportRequest.toEntity() = PassportEntity(
    surname = surname,
    givenName = givenName,
    dateOfBirth = dateOfBirth,
    sex = sex,
    birthPlace = birthPlace,
    nationality = nationality,
    issuingCountry = issuingCountry,
    passportNumber = passportNumber,
    passportType = passportType,
    nationalIdentificationNumber = nationalIdentificationNumber,
    issuingAuthority = issuingAuthority,
    issueDate = issueDate,
    expirationDate = expirationDate,
)

/** The official server requires the name of an item that is not sealed. */
private fun CipherRequest.lacksRequiredName(): Boolean =
    data == null && name.isNullOrBlank()
