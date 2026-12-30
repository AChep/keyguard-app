package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.browser.ItemReceiveReview
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.sharing.WebManifest
import com.artemchep.keyguard.platform.leParseUri
import kotlinx.collections.immutable.toPersistentList
import kotlinx.datetime.Month
import kotlin.uuid.Uuid

/** Local editor inputs. No remote IDs, ownership, match rules or linked fields cross the transfer. */
internal class ReceivedVaultItem(
    val type: DSecret.Type,
    val title: String,
    val values: Map<String, String>,
    val fields: List<DSecret.Field>,
    val uris: List<DSecret.Uri>,
    val files: List<SkeletonAttachment.Local>,
) {
    /** Keep the association after a rename, removal or reorder. User-picked files keep their own sources. */
    fun prepareSave(
        review: ItemReceiveReview,
        request: CreateRequest,
        accountType: AccountType,
    ): CreateRequest {
        val attachments = request.attachments.map { file ->
            val index = files.indexOfFirst { it.identity.id == file.id }
            if (index < 0) return@map file
            require(file is CreateRequest.Attachment.Local && file.uri == files[index].identity.uri)
            file.copy(openSource = { review.open(index) })
        }
        return request.copy(
            fields = prepareFields(request.fields, accountType),
            attachments = attachments.toPersistentList(),
            checkBeforeCommit = review::checkCanSave,
        )
    }
}

// Wire keys are matched only against supported scalar controls. Never infer a property from a localized label.
private val receivedTypes = buildMap {
    put("login.username", DSecret.Type.Login)
    put("login.password", DSecret.Type.Login)
    put("login.uri", DSecret.Type.Login)
    for (type in listOf(
        DSecret.Type.Card,
        DSecret.Type.Identity,
        DSecret.Type.BankAccount,
        DSecret.Type.DriversLicense,
        DSecret.Type.Passport,
    )) {
        vaultFields(type).forEach { put(it.id, type) }
    }
}

private val singleValues = receivedTypes.keys - "login.uri" + setOf("title", "notes")

internal fun WebManifest.toVaultItem(
    defaultTitle: String,
    defaultLabel: String,
    safeFiles: List<SkeletonAttachment.Local> = emptyList(),
): ReceivedVaultItem {
    val types = fields.mapNotNull { receivedTypes[it.kind] }.distinct()
    val singletons = fields.mapNotNull { it.kind?.takeIf(singleValues::contains) }
    // Ambiguous hints must not overwrite a value or cause it to disappear from the editor.
    val ambiguous = types.size > 1 || singletons.distinct().size != singletons.size
    val type = if (ambiguous) null else types.singleOrNull()
    val values = mutableMapOf<String, String>()
    val custom = mutableListOf<DSecret.Field>()
    val uris = mutableListOf<DSecret.Uri>()
    for (field in fields) {
        val kind = field.kind.takeUnless { ambiguous }
        when {
            kind == "login.uri" && field.value.isNotBlank() ->
                uris += DSecret.Uri(field.value, DSecret.Uri.MatchType.Never)

            kind != null && kind in singleValues && field.validScalar() -> values[kind] = field.value

            else -> custom += DSecret.Field(
                name = field.label.ifBlank { defaultLabel },
                value = field.value,
                type = field.customType(kind),
            )
        }
    }
    return ReceivedVaultItem(
        type = type ?: DSecret.Type.SecureNote,
        title = values["title"] ?: defaultTitle,
        values = values,
        fields = custom,
        uris = uris,
        files = safeFiles,
    )
}

private fun WebManifest.Field.validScalar() = when (kind) {
    "card.exp.month" -> value.toIntOrNull() in 1..Month.entries.size
    else -> value.isNotBlank()
}

private fun WebManifest.Field.customType(kind: String?) = when {
    kind == "custom.text" -> DSecret.Field.Type.Text
    kind == "custom.boolean" && value.toBooleanStrictOrNull() != null -> DSecret.Field.Type.Boolean
    else -> DSecret.Field.Type.Hidden
}

internal fun ItemReceiveReview.initialItem(
    defaultTitle: String,
    defaultLabel: String,
): ReceivedVaultItem? {
    val manifest = manifest() ?: return null
    val files = state.value.files.mapIndexed { index, file ->
        val id = Uuid.random().toString()
        val uri = leParseUri("keyguard-received:///$id")
        val identity = SkeletonAttachment.Local.Identity(id, uri, manifest.files[index].size.toLong())
        SkeletonAttachment.Local(identity, file.name, file.size)
    }
    return manifest.toVaultItem(defaultTitle, defaultLabel, files)
}
