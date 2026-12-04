package com.artemchep.keyguard.provider.bitwarden.entity.request

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.entity.CipherRepromptTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.CipherTypeEntity
import com.artemchep.keyguard.provider.bitwarden.entity.api.FieldApi
import com.artemchep.keyguard.provider.bitwarden.entity.api.IdentityRequest
import com.artemchep.keyguard.provider.bitwarden.entity.api.LoginRequest
import com.artemchep.keyguard.provider.bitwarden.entity.api.SecureNoteRequest
import com.artemchep.keyguard.provider.bitwarden.entity.api.of
import com.artemchep.keyguard.provider.bitwarden.entity.of
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CipherRequest(
    /**
     * The id of the item, only in a request for several items such as
     * [CipherBulkShareRequest]. A `null` id is left out of the JSON.
     */
    @SerialName("id")
    val id: String? = null,
    @SerialName("key")
    val key: String?,
    @SerialName("encryptedFor")
    val encryptedFor: String? = null,
    @SerialName("type")
    val type: CipherTypeEntity,
    @SerialName("organizationId")
    val organizationId: String?,
    @SerialName("folderId")
    val folderId: String?,
    /**
     * The encrypted name, or `null` for a sealed item, whose name is in
     * its [data], as the official clients send it.
     */
    @SerialName("name")
    val name: String?,
    @SerialName("notes")
    val notes: String?,
    @SerialName("favorite")
    val favorite: Boolean,
    @SerialName("login")
    val login: LoginRequest?,
    @SerialName("secureNote")
    val secureNote: SecureNoteRequest?,
    @SerialName("card")
    val card: CardRequest?,
    @SerialName("identity")
    val identity: IdentityRequest?,
    @SerialName("sshKey")
    val sshKey: SshKeyRequest?,
    @SerialName("bankAccount")
    val bankAccount: BankAccountRequest? = null,
    @SerialName("driversLicense")
    val driversLicense: DriversLicenseRequest? = null,
    @SerialName("passport")
    val passport: PassportRequest? = null,
    @SerialName("fields")
    val fields: List<FieldApi>?,
    @SerialName("passwordHistory")
    val passwordHistory: List<PasswordHistoryRequest>?,
    @SerialName("attachments")
    val attachments: Map<String, String>?,
    @SerialName("attachments2")
    val attachments2: Map<String, AttachmentRequest>?,
    @SerialName("lastKnownRevisionDate")
    val lastKnownRevisionDate: Instant?,
    @SerialName("archivedDate")
    val archivedDate: Instant?,
    @SerialName("reprompt")
    val reprompt: CipherRepromptTypeEntity,
    /**
     * The sealed document of an item of an account of encryption v2. It
     * holds the content of the item: the name, the notes, the type members,
     * the fields and the password history are left out.
     */
    @SerialName("data")
    val data: String? = null,
) {
    companion object
}

/**
 * The request for the encrypted [model]. A sealed item adds its document
 * as the [CipherRequest.data].
 */
fun CipherRequest.Companion.of(
    model: BitwardenCipher,
    folders: Map<String, String?>,
    encryptedFor: String,
) = kotlin.run {
    if (model.tags.isNotEmpty()) {
        val msg = "The tags were not transformed into the fields before forming the request!"
        throw IllegalStateException(msg)
    }

    val type = CipherTypeEntity.of(model.type)
    val reprompt = CipherRepromptTypeEntity.of(model.reprompt)
    val login = model.login
        ?.let { login ->
            LoginRequest.of(login)
        }
    val secureNote = model.secureNote
        ?.let(SecureNoteRequest::of)
    val card = model.card
        ?.let(CardRequest::of)
    val identity = model.identity
        ?.let(IdentityRequest::of)
    val sshKey = model.sshKey
        ?.let(SshKeyRequest::of)
    val bankAccount = model.bankAccount
        ?.let(BankAccountRequest::of)
    val driversLicense = model.driversLicense
        ?.let(DriversLicenseRequest::of)
    val passport = model.passport
        ?.let(PassportRequest::of)
    val fields = model.fields
        .map { field ->
            FieldApi.of(field)
        }
        .takeUnless { it.isEmpty() }
    val passwordHistory = model.passwordHistory
        .map { passwordHistory ->
            PasswordHistoryRequest.of(passwordHistory)
        }
        .takeUnless { it.isEmpty() }
    val (attachments, attachments2) = kotlin.run {
        val tmp = model.attachments
            .mapNotNull { it as? BitwardenCipher.Attachment.Remote }
            .associateBy { it.id }
        if (tmp.isEmpty()) {
            return@run null to null
        }
        val attachments = tmp
            .mapValues { it.value.fileName }
        val attachments2 = tmp
            .mapValues {
                AttachmentRequest.of(it.value)
            }
        attachments to attachments2
    }

    val keyBase64 = model.keyBase64
    CipherRequest(
        key = keyBase64,
        encryptedFor = encryptedFor,
        type = type,
        organizationId = model.organizationId,
        folderId = model.folderId
            // Folders might not include the folder id of this cipher, and
            // that could be cause because the folder was deleted.
            ?.let { folders[it] },
        name = model.name,
        notes = model.notes,
        favorite = model.favorite,
        login = login,
        secureNote = secureNote,
        card = card,
        identity = identity,
        sshKey = sshKey,
        bankAccount = bankAccount,
        driversLicense = driversLicense,
        passport = passport,
        fields = fields,
        passwordHistory = passwordHistory,
        attachments = attachments,
        attachments2 = attachments2,
        lastKnownRevisionDate = model.service.remote?.revisionDate,
        archivedDate = model.archivedDate,
        reprompt = reprompt,
    )
}
