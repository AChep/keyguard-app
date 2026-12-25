package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.FolderHierarchyMode
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.file.FileServiceImpl
import com.artemchep.keyguard.common.usecase.AddFolderRequest
import com.artemchep.keyguard.common.usecase.ResolveFolderHierarchyMode
import com.artemchep.keyguard.copy.Base64ServiceJvm
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.home.vault.add.toBaselineRequest
import com.artemchep.keyguard.provider.bitwarden.mapper.toDomain
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPendingUploadCoordinator
import com.artemchep.keyguard.provider.bitwarden.usecase.AddCipherImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.AddFolderImpl
import com.artemchep.keyguard.provider.bitwarden.usecase.CopyCipherByIdImpl
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeModelNames
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * TEST ONLY: the writers that build a whole row (`AddCipher`, `CopyCipherById`) over a native
 * account of [harness], and the edit screen's request made the way its form makes it.
 */
internal class NativeWritersHarness(val harness: NativeCommandsHarness = NativeCommandsHarness()) {
    val account = harness.account

    val addFolder = AddFolderImpl(harness.modifyDatabase, CryptoGeneratorJvm(), harness.nativeSave)

    private val hierarchy = object : ResolveFolderHierarchyMode {
        override fun invoke(accountId: AccountId): IO<FolderHierarchyMode> = io(FolderHierarchyMode.ParentId)
    }

    val addCipher = AddCipherImpl(
        modifyDatabase = harness.modifyDatabase,
        addFolder = addFolder,
        resolveFolderHierarchyMode = hierarchy,
        cryptoGenerator = CryptoGeneratorJvm(),
        getPasswordStrength = UploadTestPasswordStrength,
        gpgKeyMetadataResolver = null,
        base64Service = Base64ServiceJvm(),
        pendingUploadCoordinator = UploadTestPendingUploadCoordinator(),
        nativeSave = harness.nativeSave,
        nativeBlobs = harness.blobs,
        fileService = FileServiceImpl(),
    )

    val copyCipher = CopyCipherByIdImpl(
        modifyCipherById = harness.modifyCipherById,
        addFolder = addFolder,
        resolveFolderHierarchyMode = hierarchy,
        cryptoGenerator = CryptoGeneratorJvm(),
        modifyDatabase = harness.modifyDatabase,
        nativeSave = harness.nativeSave,
        nativeBlobs = harness.blobs,
    )

    /** A folder of the account, made through its save. */
    fun folder(name: String): String = runBlocking {
        val request = AddFolderRequest(AccountId(account.accountId), name, hierarchyMode = FolderHierarchyMode.ParentId)
        addFolder(listOf(request)).bind().single()
    }

    /** The item [cipherId] as the screens read it, with the revision of its row. */
    fun secretOf(cipherId: String): DSecret = runBlocking {
        val row = account.database.cipherQueries.getByCipherId(cipherId).executeAsOne()
        row.data_.toDomain(UploadTestPasswordStrength, revision = row.dataRevCounter)
    }

    /**
     * What the edit form gives for [secret] when its user makes [edit]: the form opened with the
     * item, as the baseline mirrors it, with its ownership and the revision it was opened with.
     */
    fun edited(
        secret: DSecret,
        edit: CreateRequest.() -> CreateRequest = { this },
    ): CreateRequest = secret.toBaselineRequest(account.now)
        .copy(
            ownership2 = ownership(secret.accountId, secret.folderId?.let(FolderInfo::Id) ?: FolderInfo.None),
            expectedVersion = CipherVersion(secret.accountId, secret.id, secret.revision),
        )
        .edit()

    /** A new item's request from [row], as the form gives it for a new item of the account. */
    fun created(
        row: BitwardenCipher,
        folder: FolderInfo = FolderInfo.None,
    ): CreateRequest = runBlocking { row.toDomain(UploadTestPasswordStrength) }
        .toBaselineRequest(account.now)
        .copy(ownership = null, ownership2 = ownership(account.accountId, folder))

    /** Saves [request] through `AddCipher`: an edit of [cipherId], or a new item. */
    suspend fun save(
        cipherId: String?,
        request: CreateRequest,
    ): String = addCipher(mapOf(cipherId to request)).bind().single()

    fun ownership(
        accountId: String,
        folder: FolderInfo = FolderInfo.None,
        collectionIds: Set<String> = emptySet(),
    ) = CreateRequest.Ownership2(
        accountId = accountId,
        folder = folder,
        organizationId = null,
        collectionIds = collectionIds,
    )
}

/** TEST ONLY: the ids of the elements of [row] with drawn ids. */
internal fun drawnIds(row: BitwardenCipher): Set<String> = buildSet {
    row.fields.forEach { add(it.elementId.value) }
    row.passwordHistory.forEach { add(it.elementId.value) }
    row.login?.uris?.forEach { add(it.elementId.value) }
    row.login?.fido2Credentials?.forEach { add(it.elementId.value) }
}

/**
 * TEST ONLY: the synced body of [row] as JSON: without what is local to a device or worked out,
 * the person's own, and the ids of elements.
 */
internal fun syncedBody(row: BitwardenCipher): JsonElement {
    val skip = (NativeModelNames.cipherLocal + NativeModelNames.cipherView + NativeModelNames.cipherWorkedOut)
        .map { it.removePrefix("/") }
    val json = NativeStrictJson.encodeToJsonElement(BitwardenCipher.serializer(), row) as JsonObject
    fun strip(
        element: JsonElement,
        path: String,
    ): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element
                .filterKeys { key -> key != "elementId" && "$path$key".removePrefix("/") !in skip }
                .mapValues { (key, value) -> strip(value, "$path$key/") },
        )

        is JsonArray -> JsonArray(element.map { strip(it, path) })

        else -> element
    }
    return strip(json, "/")
}
