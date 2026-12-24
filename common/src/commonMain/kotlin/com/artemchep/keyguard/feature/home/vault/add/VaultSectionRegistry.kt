package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.feature.editor.DraftCodec
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.presentation.editor.EditorChange

/** The IDs are also persisted key prefixes. Keep them stable across app versions. */
internal object VaultSectionRegistry {
    private val text = DraftCodec.text.sectionCodec()
    private val flag = DraftCodec.flag.sectionCodec()
    private val linked = DraftCodec<DSecret.Field.LinkedId>({ it.name }, DSecret.Field.LinkedId::valueOf)
        .sectionCodec()
    private val match = DraftCodec<MatchDetection>({ it.name }, { MatchDetection.valueOf(it) }).sectionCodec()

    private val owner = VaultSection(
        "ownership",
        { it.folderId to it.collectionIds },
        mapOf("ownership" to jsonControl<VaultOwnershipData>()),
    )
    val tags = VaultSection(
        "tag",
        DSecret::tags,
        mapOf("tag.items" to jsonControl<List<String>>(), "tag.draft" to text),
        changeId = "tag.items",
    )

    private fun hasText(row: DSecret.Field) =
        row.type == DSecret.Field.Type.Text || row.type == DSecret.Field.Type.Hidden

    val fields = VaultListSection(
        "field",
        DSecret::fields,
        elementId = { it.elementId.value },
        keyed = true,
        sameShape = { a, b -> a.type == b.type },
        members = listOf(
            RowMember("label", text) { it.name.orEmpty() },
            RowMember("text", text, ::hasText) { it.value.orEmpty() },
            RowMember("conceal", flag, ::hasText) { it.type == DSecret.Field.Type.Hidden },
            RowMember("check", flag, { it.type == DSecret.Field.Type.Boolean }) { it.value.toBoolean() },
            RowMember("linked_id", linked, { it.type == DSecret.Field.Type.Linked }) { it.linkedId },
        ),
    )
    val uris = VaultListSection(
        "uri",
        DSecret::uris,
        elementId = { it.elementId.value },
        keyed = true,
        members = listOf(
            RowMember("uri", text) { it.uri },
            RowMember("match_detection", match) { MatchDetection.valueOf(it.match) },
        ),
    )
    val passkeys = VaultListSection(
        "passkey",
        { it.login?.fido2Credentials.orEmpty() },
        elementId = { it.elementId.value },
        keyed = true,
        controls = mapOf("data" to text),
    )
    val bookmarks = VaultListSection(
        "ssh_bookmark",
        { it.sshKey?.bookmarks.orEmpty() },
        controls = mapOf("value" to text),
    )
    val attachments = VaultListSection(
        "attachment",
        DSecret::attachments,
        elementId = DSecret.Attachment::id,
        controls = mapOf("name" to text),
        recoverNewRows = false,
    )
    val attachmentRows = VaultRowDefinition<SkeletonAttachment>(attachments.id, attachments.keyed) { it.identity.id }
    val links = VaultListSection(
        "link",
        DSecret::links,
        elementId = DSecret.Link::remoteCipherId,
        controls = mapOf("data" to text),
    )
    private val ssh = object : VaultSection<DSecret.SshKey?>(
        "sshKey",
        DSecret::sshKey,
        mapOf("sshKey.sshKey" to text, "sshKey.certificate" to text),
    ) {
        override fun changes(
            before: DSecret,
            after: DSecret,
        ): List<EditorChange> = buildList {
            fun key(item: DSecret) = read(item)?.copy(certificate = null, bookmarks = emptyList())
            if (key(before) != key(after)) add(EditorChange("sshKey.sshKey"))
            if (read(before)?.certificate != read(after)?.certificate) add(EditorChange("sshKey.certificate"))
        }
    }
    private val gpg = VaultSection(
        "gpgKey",
        DSecret::gpgKey,
        mapOf("gpgKey.gpgKey" to text),
        changeId = "gpgKey.gpgKey",
    )
    val all = listOf(owner, tags, fields, uris, passkeys, ssh, bookmarks, gpg, attachments, links)
    private val byId = all.associateBy { it.id }.also { require(it.size == all.size) }
    val identified = all.filterIsInstance<VaultListSection<*>>().filter { it.keyed }

    fun forKey(key: String) = byId[key.substringBefore('.')]
    fun codec(key: String) = forKey(key)?.codec(key)
}
