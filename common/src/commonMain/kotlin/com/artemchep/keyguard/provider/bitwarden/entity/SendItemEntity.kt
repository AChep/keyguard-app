package com.artemchep.keyguard.provider.bitwarden.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames
import kotlin.time.Instant

/**
 * The item of an item send: a copy of one vault item, sealed with the key of
 * the send, see [SealedCipherDataEntity], and what is known about the item
 * it was copied from.
 */
@Serializable
data class SendItemEntity(
    @JsonNames("encryptionVersion")
    @SerialName("EncryptionVersion")
    val encryptionVersion: Int? = null,
    /**
     * The sealed document of the item. The server sends it as a string
     * of JSON; an object is read the same way.
     */
    @JsonNames("data")
    @SerialName("Data")
    val data: JsonElement? = null,
    @JsonNames("metadata")
    @SerialName("Metadata")
    val metadata: SendItemMetadataEntity? = null,
)

@Serializable
data class SendItemMetadataEntity(
    /** The ID of the vault item that was copied, in plain text. */
    @JsonNames("itemId")
    @SerialName("ItemId")
    val itemId: String? = null,
    /** The name of the folder of the item, encrypted with the key of the send. */
    @JsonNames("folderName")
    @SerialName("FolderName")
    val folderName: String? = null,
    /** The names of the collections of the item, encrypted with the key of the send. */
    @JsonNames("collectionNames")
    @SerialName("CollectionNames")
    val collectionNames: List<String>? = null,
    /** The name of the organization of the item, in plain text. */
    @JsonNames("organizationName")
    @SerialName("OrganizationName")
    val organizationName: String? = null,
    @JsonNames("creationDate")
    @SerialName("CreationDate")
    val creationDate: Instant? = null,
    @JsonNames("revisionDate")
    @SerialName("RevisionDate")
    val revisionDate: Instant? = null,
)
