package com.artemchep.keyguard.apple.model

import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.component.formatCardNumber
import com.artemchep.keyguard.feature.home.vault.component.obscureCardNumber
import com.artemchep.keyguard.feature.home.vault.component.vaultItemReferenceLabel
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.model.Visibility
import com.artemchep.keyguard.feature.localization.textResource
import com.artemchep.keyguard.feature.tags.TagsFieldModel
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.SimpleNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.plus
import org.jetbrains.compose.resources.StringResource

/** One option of a settings picker (dropdown). [id] is an opaque, stable key. */
data class SettingOptionSnapshot(
    val id: String,
    val title: String,
    val selected: Boolean,
)

/**
 * A text field. The edit closure stays Kotlin-side, keyed by [id]; SwiftUI echoes [id] back through the
 * owning screen's `set…` method to reach it. [vlType] / [vlText] carry the optional inline validation
 * banner (severity name + message).
 */
data class TextFieldSnapshot(
    val id: String,
    val text: String,
    val textRevision: Int,
    val placeholder: String?,
    val error: String?,
    val vlType: String?,
    val vlText: String?,
    val editable: Boolean,
) {
    companion object {
        fun empty(id: String = "") = TextFieldSnapshot(
            id = id,
            text = "",
            textRevision = 0,
            placeholder = null,
            error = null,
            vlType = null,
            vlText = null,
            editable = false,
        )
    }
}

internal fun TextFieldModel.toFieldSnapshot(
    id: String = state.id,
    placeholder: String? = hint,
): TextFieldSnapshot = TextFieldSnapshot(
    id = id,
    text = text,
    textRevision = textRevision,
    placeholder = placeholder,
    error = error,
    vlType = vl?.type?.name,
    vlText = vl?.text,
    editable = onChange != null,
)

/** Also registers the live [onChange] into [handlers] under [id], for the owning screen's `set…(id, text)`. */
internal fun TextFieldModel.toFieldSnapshot(
    handlers: MutableMap<String, (String) -> Unit>,
    id: String = state.id,
    placeholder: String? = hint,
): TextFieldSnapshot {
    onChange?.let { handlers[id] = it }
    return toFieldSnapshot(id = id, placeholder = placeholder)
}

/**
 * A tags editor: chips plus the [draft] of the tag being typed. The commands take a string and go
 * through the owning screen's `set…(id, text)`, like a text field does: [commitId] adds the tags from
 * a text (a picked suggestion or the draft), [removeId] removes a tag, and [editId] moves a tag back
 * into the draft. A null id means the command is not available.
 */
data class TagsFieldSnapshot(
    val tags: List<String>,
    val draft: TextFieldSnapshot,
    val suggestions: List<TagSuggestionSnapshot>,
    val commitId: String?,
    val removeId: String?,
    val editId: String?,
)

/**
 * A tag that exists in the vault; [usage] is the number of items that have it. [matchStart] and
 * [matchEnd] are the UTF-16 range of the [name] that matches the draft, -1 if there is none.
 */
data class TagSuggestionSnapshot(
    val name: String,
    val usage: Int,
    val matchStart: Int,
    val matchEnd: Int,
)

/** Also registers the draft and the commands into [handlers], prefixing their ids with [id]. */
internal fun TagsFieldModel.toTagsSnapshot(
    id: String,
    handlers: MutableMap<String, (String) -> Unit>,
): TagsFieldSnapshot {
    fun command(
        name: String,
        block: ((String) -> Unit)?,
    ): String? = block?.let {
        val commandId = "$id:$name"
        handlers[commandId] = it
        commandId
    }

    return TagsFieldSnapshot(
        tags = tags,
        draft = draft.toFieldSnapshot(handlers, id = "$id:draft"),
        suggestions = suggestions.map { suggestion ->
            TagSuggestionSnapshot(
                name = suggestion.name,
                usage = suggestion.usage,
                matchStart = suggestion.match?.first ?: -1,
                matchEnd = suggestion.match?.let { it.last + 1 } ?: -1,
            )
        },
        commitId = command("commit", onCommit),
        removeId = command("remove", onRemove),
        editId = command("edit", onEdit),
    )
}

private class ItemReveal(
    val visible: Boolean,
    val actionId: String? = null,
    val locked: Boolean = false,
    val includeValue: Boolean = visible,
) {
    companion object {
        val Locked = ItemReveal(visible = false, locked = true)
        val Visible = ItemReveal(visible = true)

        // Swift can mask values and card numbers locally. Notes always require visibility.
        val LocalMask = ItemReveal(visible = false, includeValue = true)
    }
}

/**
 * Registers item actions in [actionHandlers]. With [reveals], Vault, Send and Account
 * withhold concealed fields until the shared visibility handler approves the request.
 * Pass [attachmentScope] for live transfers so byte progress can update independently.
 */
internal suspend fun buildVaultItemSnapshots(
    items: List<VaultViewItem>,
    leContext: LeContext,
    actionHandlers: MutableMap<String, () -> Unit>,
    reveals: DetailReveals? = null,
    attachmentScope: CoroutineScope? = null,
): List<VaultItemSnapshot> {
    val out = ArrayList<VaultItemSnapshot>()
    val revealedIds = reveals?.ids?.value.orEmpty()

    fun reveal(
        id: String,
        visibility: Visibility,
        concealed: Boolean = visibility.concealed,
    ): ItemReveal = when {
        visibility.hidden -> ItemReveal.Locked
        !concealed -> ItemReveal.Visible
        reveals == null -> ItemReveal.LocalMask
        else -> ItemReveal(
            visible = id in revealedIds,
            actionId = reveals.register(id, visibility, actionHandlers),
        )
    }

    suspend fun List<ContextItem>.toActionSnapshots(itemId: String): List<VaultActionSnapshot> {
        val keys = ActionKeyAllocator(itemId)
        val acc = ArrayList<VaultActionSnapshot>()
        for (ci in this) {
            if (ci !is FlatItemAction) continue
            val title = textResource(ci.title, leContext)
            val actionId = keys.keyFor(ci, title)
            ci.onClick?.let { actionHandlers[actionId] = it }
            acc += VaultActionSnapshot(
                id = actionId,
                title = title,
                isCopy = ci.type == FlatItemAction.Type.COPY,
                iconName = ci.icon.toActionIconName(),
                danger = ci.danger,
            )
        }
        return acc
    }

    suspend fun registerAction(
        itemId: String,
        onClick: (() -> Unit)?,
        title: StringResource,
        suffix: String = "onclick",
    ): VaultActionSnapshot? {
        onClick ?: return null
        val actionId = "$itemId:$suffix"
        actionHandlers[actionId] = onClick
        return VaultActionSnapshot(actionId, textResource(title, leContext), isCopy = false)
    }

    for (item in items) {
        when (item) {
            is VaultViewItem.Value -> {
                val reveal = reveal(item.id, item.visibility)
                val reference = item.reference?.let { reference ->
                    val label = vaultItemReferenceLabel(
                        item = reference.item,
                        field = reference.field,
                    )
                    VaultReferenceSnapshot(
                        title = label.title,
                        text = label.text,
                        unavailable = label.unavailable,
                        clickActionId = reference.onClick?.let { onClick ->
                            "${item.id}:reference".also { id -> actionHandlers[id] = onClick }
                        },
                    )
                }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.VALUE,
                    title = item.title,
                    text = if (reveal.includeValue) item.value else null,
                    concealed = item.visibility.concealed,
                    monospace = item.monospace,
                    colorize = item.colorize,
                    launchUrl = null,
                    switchValue = false,
                    actions = item.dropdown.toActionSnapshots(item.id),
                    avatarUrl = item.avatar?.value?.url,
                    shapeState = item.shapeState,
                    isVisible = reveal.includeValue,
                    revealActionId = reveal.actionId,
                    revealLocked = reveal.locked,
                    reference = reference,
                    label = item.label,
                )
            }

            is VaultViewItem.Totp -> {
                val local = item.localStateFlow.value
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.TOTP,
                    title = item.title,
                    text = null,
                    concealed = false,
                    monospace = true,
                    totp = TotpFieldSnapshot.loading,
                    launchUrl = null,
                    switchValue = false,
                    actions = local.dropdown.toActionSnapshots(item.id),
                    shapeState = item.shapeState,
                )
            }

            is VaultViewItem.Uri -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.URI,
                title = item.title.text,
                text = item.text,
                concealed = false,
                monospace = false,
                colorize = item.colorize,
                launchUrl = item.text,
                switchValue = false,
                actions = item.dropdown.toActionSnapshots(item.id),
                shapeState = item.shapeState,
                uriIcon = item.iconSource.toUriIconSnapshot(),
                uriOverrides = item.overrides.mapIndexed { index, override ->
                    VaultUriOverrideSnapshot(
                        title = override.title,
                        text = override.text,
                        error = override.error,
                        // Each override has its own menu; prefix its ids so they
                        // never collide with the URI's own actions.
                        actions = override.dropdown.toActionSnapshots("${item.id}:override:$index"),
                    )
                },
                dragUrl = item.drag?.url,
            )

            is VaultViewItem.Note -> {
                val reveal = reveal(item.id, item.visibility)
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.NOTE,
                    title = null,
                    text = if (reveal.visible) item.content.text else null,
                    concealed = item.visibility.concealed,
                    isVisible = reveal.visible,
                    revealActionId = reveal.actionId,
                    revealLocked = reveal.locked,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = emptyList(),
                    markdown = item.content is VaultViewItem.Note.Content.Markdown,
                )
            }

            is VaultViewItem.Section -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.SECTION,
                title = item.text,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = emptyList(),
            )

            is VaultViewItem.Table -> {
                // SwiftUI has no table row, so flatten it: the optional header becomes a
                // SECTION, then each row is a monospace VALUE (fingerprints / algorithms /
                // key ids read best fixed-width). The menu of the table goes to the first
                // row only: a row with a copy action also shows a button for it.
                item.title?.let { title ->
                    out += VaultItemSnapshot(
                        id = "${item.id}:header",
                        kind = VaultItemKind.SECTION,
                        title = title,
                        text = null,
                        concealed = false,
                        monospace = false,
                        launchUrl = null,
                        switchValue = false,
                        actions = emptyList(),
                    )
                }
                item.rows.forEachIndexed { rowIndex, row ->
                    val rowId = "${item.id}:row:$rowIndex"
                    out += VaultItemSnapshot(
                        id = rowId,
                        kind = VaultItemKind.VALUE,
                        title = row.title,
                        text = row.value,
                        concealed = false,
                        monospace = true,
                        launchUrl = null,
                        switchValue = false,
                        actions = if (rowIndex == 0) {
                            item.dropdown.toActionSnapshots(rowId)
                        } else {
                            emptyList()
                        },
                    )
                }
            }

            is VaultViewItem.Label -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.LABEL,
                title = null,
                text = item.text.text,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = emptyList(),
                clickActionId = item.onClick?.let { onClick ->
                    "${item.id}:onclick".also { id -> actionHandlers[id] = onClick }
                },
                labelLinkRanges = item.text.spanStyles.flatMap { listOf(it.start, it.end) },
            )

            is VaultViewItem.Switch -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.TOGGLE,
                title = item.title,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = item.value,
                actions = item.dropdown.toActionSnapshots(item.id),
                shapeState = item.shapeState,
            )

            is VaultViewItem.Link -> {
                // There is no native linked-item row, so a cipher link becomes a tappable
                // ACTION row carrying the target's name / subtitle.
                val actionId = "${item.id}:onclick"
                item.onClick?.let { actionHandlers[actionId] = it }
                val title = item.presentation?.title?.text
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.ACTION,
                    title = title,
                    text = item.presentation?.text,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = if (item.onClick != null && title != null) {
                        listOf(VaultActionSnapshot(actionId, title, isCopy = false))
                    } else {
                        emptyList()
                    },
                    shapeState = item.shapeState,
                    clickActionId = actionId.takeIf { item.onClick != null },
                )
            }

            is VaultViewItem.Status -> {
                val action = item.action?.let {
                    val id = "${item.id}:onclick"
                    actionHandlers[id] = it.onClick
                    VaultActionSnapshot(id, it.title, isCopy = false)
                }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.STATUS,
                    title = item.text,
                    text = null,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = listOfNotNull(action),
                    shapeState = item.shapeState,
                    clickActionId = action?.id,
                    alertSeverity = if (item.error) VaultAlertSeverity.ERROR else null,
                )
            }

            is VaultViewItem.Action -> {
                val actionId = "${item.id}:onclick"
                item.onClick?.let { actionHandlers[actionId] = it }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.ACTION,
                    title = item.title,
                    text = item.text,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = if (item.onClick != null) {
                        listOf(VaultActionSnapshot(actionId, item.title, isCopy = false, danger = item.danger))
                    } else {
                        emptyList()
                    },
                    shapeState = item.shapeState,
                    badgeCount = item.counter,
                )
            }

            is VaultViewItem.Button -> {
                val actionId = "${item.id}:onclick"
                actionHandlers[actionId] = item.onClick
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.BUTTON,
                    title = null,
                    text = item.text,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = listOf(VaultActionSnapshot(actionId, item.text, isCopy = false)),
                )
            }

            is VaultViewItem.Card -> {
                // Mirrors the Compose `VaultViewCardItem` header. The producer emits the
                // expiry / CVV / valid-from rows SEPARATELY as localized VALUE rows, so do
                // NOT re-flatten them here.
                val card = item.data
                val number = card.number
                val numberConcealed = item.visibility.concealed && number != null
                val reveal = reveal(item.id, item.visibility, numberConcealed)
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.CARD,
                    title = null,
                    text = card.cardholderName,
                    concealed = numberConcealed,
                    monospace = true,
                    launchUrl = null,
                    switchValue = false,
                    actions = item.dropdown.toActionSnapshots(item.id),
                    shapeState = item.shapeState,
                    // Falls back to the credit-card type, like the Compose item.
                    cardBrand = card.brand ?: card.creditCardType?.name,
                    cardNumberFormatted = if (reveal.includeValue) number?.let(::formatCardNumber) else null,
                    cardNumberObscured = number?.let(::obscureCardNumber),
                    isVisible = reveal.visible,
                    revealActionId = reveal.actionId,
                    revealLocked = reveal.locked,
                )
            }

            is VaultViewItem.Identity -> {
                // Mirrors the Compose `VaultViewIdentityItem` header. The producer emits
                // every identity field SEPARATELY as a localized VALUE row, so do NOT
                // re-flatten them here.
                val idn = item.data
                val name = listOfNotNull(idn.firstName, idn.middleName, idn.lastName)
                    .joinToString(separator = " ")
                    .ifBlank { null }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.IDENTITY,
                    title = idn.title?.takeIf { it.isNotBlank() },
                    text = name,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = item.actions.toActionSnapshots(item.id),
                )
            }

            is VaultViewItem.ReusedPassword -> {
                out += alertSnapshot(
                    item.id,
                    textResource(Res.string.reused_password, leContext),
                    textResource(
                        Res.plurals.reused_password_items_count_plural,
                        leContext,
                        item.count,
                        item.count,
                    ),
                    registerAction(item.id, item.onClick, Res.string.open_action),
                    shapeState = item.shapeState,
                    severity = VaultAlertSeverity.ERROR,
                )
            }

            is VaultViewItem.InactiveTotp -> {
                out += alertSnapshot(
                    item.id,
                    textResource(Res.string.twofa_available, leContext),
                    null,
                    registerAction(item.id, item.onClick, Res.string.open_action),
                    shapeState = item.shapeState,
                    severity = VaultAlertSeverity.WARNING,
                )
            }

            is VaultViewItem.InactivePasskey -> {
                out += alertSnapshot(
                    item.id,
                    textResource(Res.string.passkey_available, leContext),
                    null,
                    registerAction(item.id, item.onClick, Res.string.open_action),
                    shapeState = item.shapeState,
                    severity = VaultAlertSeverity.INFO,
                )
            }

            is VaultViewItem.Passkey -> {
                val useActions = listOfNotNull(
                    registerAction(item.id, item.onUse, Res.string.passkey_use_short, suffix = "use"),
                )
                val clickActionId = item.onClick?.let { onClick ->
                    "${item.id}:onclick".also { id -> actionHandlers[id] = onClick }
                }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.PASSKEY,
                    title = item.value,
                    text = item.source.rpId,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = useActions,
                    shapeState = item.shapeState,
                    clickActionId = clickActionId,
                )
            }

            is VaultViewItem.Error -> {
                out += alertSnapshot(
                    item.id,
                    item.name,
                    item.message,
                    registerAction(item.id, item.onRetry, Res.string.retry),
                    shapeState = item.shapeState,
                )
            }

            is VaultViewItem.Info -> {
                out += alertSnapshot(item.id, item.name, item.message)
            }

            is VaultViewItem.Planeta -> {
                val title = textResource(Res.string.fingerprint, leContext)
                out += alertSnapshot(item.id, title, item.fingerprint)
            }

            is VaultViewItem.Tags -> {
                val actions = item.tags.mapIndexed { index, tag ->
                    val actionId = "${item.id}:tag:$index"
                    actionHandlers[actionId] = { item.onClick(tag) }
                    VaultActionSnapshot(actionId, tag, isCopy = false)
                }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.TAGS,
                    title = null,
                    text = null,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = actions,
                )
            }

            is VaultViewItem.Folder -> {
                // Breadcrumb nodes ride in [actions]; the row opens the folder.
                val nodes = item.nodes.mapIndexed { index, node ->
                    val actionId = "${item.id}:node:$index"
                    actionHandlers[actionId] = node.onClick
                    VaultActionSnapshot(actionId, node.name, isCopy = false)
                }
                val clickActionId = "${item.id}:onclick"
                    .also { id -> actionHandlers[id] = item.onClick }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.FOLDER,
                    title = null,
                    text = null,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = nodes,
                    shapeState = item.shapeState,
                    clickActionId = clickActionId,
                )
            }

            is VaultViewItem.Organization -> {
                val clickActionId = "${item.id}:onclick"
                    .also { id -> actionHandlers[id] = item.onClick }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.ORGANIZATION,
                    title = item.title,
                    text = null,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = emptyList(),
                    shapeState = item.shapeState,
                    clickActionId = clickActionId,
                )
            }

            is VaultViewItem.Collection -> {
                val clickActionId = "${item.id}:onclick"
                    .also { id -> actionHandlers[id] = item.onClick }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.COLLECTION,
                    title = item.title,
                    text = null,
                    concealed = false,
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = emptyList(),
                    shapeState = item.shapeState,
                    clickActionId = clickActionId,
                )
            }

            is VaultViewItem.QuickActions -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.QUICK_ACTIONS,
                title = null,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = item.actions.toActionSnapshots(item.id),
            )

            is VaultViewItem.QuickBadges -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.QUICK_BADGES,
                title = null,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = emptyList(),
                badges = item.actions.map { badge ->
                    VaultBadgeSnapshot(
                        title = textResource(badge.title, leContext),
                        text = badge.text?.let { textResource(it, leContext) },
                    )
                },
            )

            is VaultViewItem.Attachment -> {
                val att = item.item
                val status = att.statusState.value
                val offline = att.offlineState?.value
                val progress = if (attachmentScope != null &&
                    (status is AttachmentItem.Status.Loading || offline is OfflineAttachmentStatus.Saving)
                ) {
                    AttachmentProgressSource(attachmentScope, att)
                } else {
                    null
                }
                val clickActionId = att.preview?.onClick?.let { onClick ->
                    "${item.id}:onclick".also { id -> actionHandlers[id] = onClick }
                }
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.ATTACHMENT,
                    title = att.name,
                    text = att.size,
                    concealed = false,
                    monospace = false,
                    launchUrl = (status as? AttachmentItem.Status.Downloaded)?.localUrl,
                    switchValue = false,
                    actions = att.actionsState.value.toActionSnapshots(item.id),
                    shapeState = item.shapeState,
                    clickActionId = clickActionId,
                    attachment = status.toFieldSnapshot().copy(
                        drag = item.drag?.let(::AttachmentDragSnapshot),
                        offline = offline?.toSnapshotOrNull(),
                        updates = progress,
                    ),
                )
            }

            is VaultViewItem.Qr -> {
                val concealed = item.content as? VaultViewItem.Qr.Content.Concealed
                val code = item.content as? VaultViewItem.Qr.Content.Revealed
                out += VaultItemSnapshot(
                    id = item.id,
                    kind = VaultItemKind.QR,
                    title = null,
                    text = code?.data,
                    concealed = concealed != null,
                    isVisible = code != null,
                    revealActionId = concealed?.let {
                        "${item.id}:reveal".also { id -> actionHandlers[id] = it.onReveal }
                    },
                    monospace = false,
                    launchUrl = null,
                    switchValue = false,
                    actions = emptyList(),
                )
            }

            // A grouped form sets rows apart with a new section, not a line.
            is VaultViewItem.Divider -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.SECTION,
                title = null,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = emptyList(),
            )

            is VaultViewItem.Spacer -> out += VaultItemSnapshot(
                id = item.id,
                kind = VaultItemKind.SPACER,
                title = null,
                text = null,
                concealed = false,
                monospace = false,
                launchUrl = null,
                switchValue = false,
                actions = emptyList(),
                spacerHeight = item.height.value,
            )
        }
    }

    return out
}

/**
 * Registers each action's handler into [actionHandlers] under an id scoped by [idPrefix]. Pass a distinct
 * [idPrefix] (e.g. `"header"`) so the ids cannot collide with row ids.
 */
internal suspend fun List<FlatItemAction>.toHeaderActionSnapshots(
    idPrefix: String,
    leContext: LeContext,
    actionHandlers: MutableMap<String, () -> Unit>,
): List<VaultActionSnapshot> {
    val acc = ArrayList<VaultActionSnapshot>(size)
    val keys = ActionKeyAllocator(idPrefix)
    forEach { action ->
        val title = textResource(action.title, leContext)
        val actionId = keys.keyFor(action, title)
        action.onClick?.let { actionHandlers[actionId] = it }
        acc += VaultActionSnapshot(
            id = actionId,
            title = title,
            isCopy = action.type == FlatItemAction.Type.COPY,
            danger = action.danger,
        )
    }
    return acc
}

/** [action], when present, must already be registered in the caller's action handlers. */
internal fun alertSnapshot(
    id: String,
    title: String,
    message: String?,
    action: VaultActionSnapshot? = null,
    shapeState: Int = -1,
    severity: VaultAlertSeverity? = null,
): VaultItemSnapshot = VaultItemSnapshot(
    id = id,
    kind = VaultItemKind.ALERT,
    title = title,
    text = message,
    concealed = false,
    monospace = false,
    launchUrl = null,
    switchValue = false,
    actions = listOfNotNull(action),
    shapeState = shapeState,
    alertSeverity = severity,
)

/** Semantic emphasis for a notice in the native detail UI. */
enum class VaultAlertSeverity {
    ERROR,
    WARNING,
    INFO,
}

/** An OK note reads as plain information. */
internal val SimpleNote.Type.alertSeverity: VaultAlertSeverity
    get() = when (this) {
        SimpleNote.Type.ERROR -> VaultAlertSeverity.ERROR
        SimpleNote.Type.WARNING -> VaultAlertSeverity.WARNING
        SimpleNote.Type.OK,
        SimpleNote.Type.INFO,
        -> VaultAlertSeverity.INFO
    }

/** Discriminator for the flat [VaultItemSnapshot] projected from a [VaultViewItem]. */
enum class VaultItemKind {
    VALUE,
    TOTP,
    URI,
    STATUS,
    NOTE,
    SECTION,
    LABEL,
    TOGGLE,
    ACTION,
    BUTTON,
    ALERT,
    PASSKEY,
    TAGS,
    FOLDER,
    ORGANIZATION,
    COLLECTION,
    QUICK_ACTIONS,
    QUICK_BADGES,
    ATTACHMENT,
    QR,
    SPACER,

    /** The card header; the expiry, CVV and other card fields arrive as separate VALUE rows. */
    CARD,

    /**
     * The identity header: [VaultItemSnapshot.title] is the honorific (Mr./Mrs./…), [VaultItemSnapshot.text]
     * the full name, and the actions are the quick-action buttons. Each field arrives as a separate VALUE row.
     */
    IDENTITY,
}

/** A menu / button action; [id] routes back through the owning screen's `invoke…` method. */
data class VaultActionSnapshot(
    val id: String,
    val title: String,
    val isCopy: Boolean,
    /** SF Symbol name of the icon; `null` when the shared icon has no SF Symbol mapping (most menu actions). */
    val iconName: String? = null,
    /** `true` when this action opens a new group in an overflow menu; SwiftUI draws a divider before it. */
    val startsSection: Boolean = false,
    /** The on/off state of a toggle-backed overflow action, rendered as a checkmark; `null` for plain actions. */
    val switchState: Boolean? = null,
    /** `true` for a destructive action, so SwiftUI can give it the destructive role. */
    val danger: Boolean = false,
)

/**
 * Only the icons shown on labelled buttons (the identity quick actions) are mapped; for anything else
 * SwiftUI falls back to a text-only button.
 */
private fun ImageVector?.toActionIconName(): String? = when (this?.name) {
    "Outlined.Call" -> "phone"
    "Outlined.Textsms" -> "message"
    "Outlined.Email" -> "envelope"
    "Outlined.Directions" -> "location.fill"
    else -> null
}

/** A display-only chip of a [VaultItemKind.QUICK_BADGES] row. */
data class VaultBadgeSnapshot(
    val title: String,
    val text: String?,
)

/** The download state of a [VaultItemKind.ATTACHMENT] row. */
enum class AttachmentStatusKind {
    NONE,
    LOADING,
    FAILED,
    DOWNLOADED,
    PENDING_UPLOAD,
}

/**
 * Sampled from the shared [AttachmentItem] each time the snapshot rebuilds. [progress] is the downloaded
 * fraction (0..1), or -1 when indeterminate.
 */
data class AttachmentFieldSnapshot(
    val status: AttachmentStatusKind,
    val progress: Float,
    val downloadedText: String?,
    val autoResume: Boolean,
    val drag: AttachmentDragSnapshot? = null,
    val offline: AttachmentOfflineSnapshot? = null,
    val updates: AttachmentProgressSource? = null,
)

internal fun AttachmentItem.Status.toFieldSnapshot(): AttachmentFieldSnapshot = when (val status = this) {
    is AttachmentItem.Status.None -> AttachmentFieldSnapshot(
        status = AttachmentStatusKind.NONE,
        progress = 0f,
        downloadedText = null,
        autoResume = false,
    )

    is AttachmentItem.Status.Loading -> {
        val downloaded = status.downloaded
        val total = status.total
        AttachmentFieldSnapshot(
            status = AttachmentStatusKind.LOADING,
            progress = progressFraction(downloaded, total),
            downloadedText = downloaded?.let(::humanReadableByteCountSI),
            autoResume = false,
        )
    }

    is AttachmentItem.Status.Failed -> AttachmentFieldSnapshot(
        status = AttachmentStatusKind.FAILED,
        progress = 0f,
        downloadedText = null,
        autoResume = status.autoResume,
    )

    is AttachmentItem.Status.Downloaded -> AttachmentFieldSnapshot(
        status = AttachmentStatusKind.DOWNLOADED,
        progress = 1f,
        downloadedText = null,
        autoResume = false,
    )

    is AttachmentItem.Status.PendingUpload -> AttachmentFieldSnapshot(
        status = AttachmentStatusKind.PENDING_UPLOAD,
        progress = 0f,
        downloadedText = null,
        autoResume = false,
    )
}

/** The state of the offline copy of a synced attachment. */
enum class AttachmentOfflineStatusKind {
    SAVING,

    /** Waits for a network the setting that keeps every attachment offline allows. */
    WAITING,
    AVAILABLE,
    FAILED,
}

/**
 * The offline copy of a synced attachment; `null` in place of it means the attachment is not kept
 * offline. [progress] is the saved fraction (0..1), or -1 when indeterminate.
 */
data class AttachmentOfflineSnapshot(
    val status: AttachmentOfflineStatusKind,
    val progress: Float,
)

internal fun OfflineAttachmentStatus.toSnapshotOrNull(): AttachmentOfflineSnapshot? = when (this) {
    is OfflineAttachmentStatus.None -> null
    is OfflineAttachmentStatus.Saving -> AttachmentOfflineSnapshot(
        status = AttachmentOfflineStatusKind.SAVING,
        progress = progressFraction(downloaded, total),
    )

    is OfflineAttachmentStatus.WaitingForNetwork -> AttachmentOfflineSnapshot(
        status = AttachmentOfflineStatusKind.WAITING,
        progress = 0f,
    )

    is OfflineAttachmentStatus.Available -> AttachmentOfflineSnapshot(
        status = AttachmentOfflineStatusKind.AVAILABLE,
        progress = 1f,
    )

    is OfflineAttachmentStatus.Failed -> AttachmentOfflineSnapshot(
        status = AttachmentOfflineStatusKind.FAILED,
        progress = 0f,
    )
}

/** The transferred fraction (0..1), or -1 when the size is unknown. */
private fun progressFraction(downloaded: Long?, total: Long?): Float =
    if (downloaded != null && total != null && total > 0L) {
        (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    } else {
        -1f
    }

/**
 * One row of the vault item detail; the populated fields depend on [kind]. [text] is the primary value,
 * masked in the UI when [concealed].
 */
data class VaultItemSnapshot(
    val id: String,
    val kind: VaultItemKind,
    val title: String?,
    val text: String?,
    val concealed: Boolean,
    val monospace: Boolean,
    val totp: TotpFieldSnapshot? = null,
    val launchUrl: String?,
    val switchValue: Boolean,
    val actions: List<VaultActionSnapshot>,
    // NOTE only: render [text] as Markdown (the preference is on and the body parses).
    val markdown: Boolean = false,
    // VALUE only: the username row's Gravatar; null when the preference is off.
    val avatarUrl: String? = null,
    /** A ShapeState bitmask (START/END/CENTER/ALL) from the producer's transformShapes(); -1 = not grouped. */
    val shapeState: Int = -1,
    /** The row's own tap action; null when the row itself is not tappable. */
    val clickActionId: String? = null,
    val badges: List<VaultBadgeSnapshot> = emptyList(),
    val attachment: AttachmentFieldSnapshot? = null,
    /** URI only: the link the row offers by drag; null when it offers none. */
    val dragUrl: String? = null,
    /** SPACER height in points. */
    val spacerHeight: Float = 0f,
    /**
     * CARD only: the brand label drawn above the number; null when unknown. [text] holds the
     * cardholder name and the number's reveal toggle reuses [concealed].
     */
    val cardBrand: String? = null,
    /** CARD only: the number with group spaces; null while the plaintext is withheld (see [isVisible]). */
    val cardNumberFormatted: String? = null,
    /** CARD only: the number with leading digits replaced with •; always safe to send. */
    val cardNumberObscured: String? = null,
    /**
     * VALUE / CARD / QR reveal gating: whether the producer
     * reports the concealed field as revealed. While a concealed field is NOT visible, the bridge withholds
     * the plaintext entirely ([text] / [cardNumberFormatted] are null), so SwiftUI cannot leak it by flipping
     * a local @State. Always `true` for non-concealed rows.
     */
    val isVisible: Boolean = true,
    /**
     * The action to request a reveal. QR uses the producer's Wi-Fi grant. VALUE / CARD run the
     * shared producer's `Visibility.transformUserEvent`, i.e. the SAME `executeWithRePrompt` path the copy
     * action uses — so on a master-password-reprompt cipher the elevated-access dialog fires FIRST, and only
     * on success does the producer re-emit the snapshot with the value + [isVisible] = true. `null` for
     * non-concealable rows; invoking it never discloses anything by itself.
     */
    val revealActionId: String? = null,
    /**
     * VALUE / CARD only: the field is concealed by an org "hide passwords" policy (Visibility.hidden), so
     * the secret can NEVER be revealed (not even behind a reprompt), exactly as Compose renders no reveal
     * toggle for it. When true the bridge withholds the plaintext ([text] / [cardNumberFormatted] are null),
     * [isVisible] is false, [revealActionId] is null, and SwiftUI must render the masked value with NO eye
     * toggle (and must NOT fall back to a local @State reveal). Distinguishes a cipher-detail policy-masked
     * field from a Send/Account concealed field, which keeps the local reveal toggle.
     */
    val revealLocked: Boolean = false,
    /** ALERT and STATUS rows. A null severity keeps the ordinary action / message presentation. */
    val alertSeverity: VaultAlertSeverity? = null,
    // VALUE / URI only: use password character colors.
    val colorize: Boolean = false,
    // URI only: resolved artwork and its loading/disabled/failure placeholder.
    val uriIcon: UriIconSnapshot? = null,
    // URI only: the enabled URL overrides that match this URI.
    val uriOverrides: List<VaultUriOverrideSnapshot> = emptyList(),
    // VALUE only: the item and the field the value is read from.
    val reference: VaultReferenceSnapshot? = null,
    // VALUE only: a short label shown next to the value, such as "Primary".
    val label: String? = null,
    // ACTION only: a count shown next to the row; null when there is none.
    val badgeCount: Int? = null,
    /** LABEL only: UTF-16 start and end pairs of the linked arguments in [text]. */
    val labelLinkRanges: List<Int> = emptyList(),
)

/**
 * A URL override that matches a URI: its [title] and the expanded URL as [text].
 * When [error] is true, [text] is the reason the URL could not be built and
 * [actions] is empty.
 */
data class VaultUriOverrideSnapshot(
    val title: String,
    val text: String,
    val error: Boolean,
    val actions: List<VaultActionSnapshot>,
)

/**
 * The item and the field a value is read from, or the field and an error if
 * the item is not available; [clickActionId] opens the item, `null` if it can not.
 * [text] is `null` if the item has no name, or is not available: the UI shows
 * the error text in its place.
 */
data class VaultReferenceSnapshot(
    val title: String,
    val text: String?,
    val unavailable: Boolean,
    val clickActionId: String?,
)

enum class VaultFilterItemKind {
    /** A collapsible group header (Account, Type, Folder, …). */
    SECTION,

    /** A single toggleable filter. */
    ITEM,
}

/** One row of a shared filter tree; toggle or expand it via its handler [id]. */
data class VaultFilterItemSnapshot(
    val id: String,
    val kind: VaultFilterItemKind,
    val sectionId: String,
    val title: String,
    val text: String?,
    val checked: Boolean,
    val enabled: Boolean,
    val expanded: Boolean,
    val indent: Int,
)

enum class VaultSortItemKind {
    SECTION,
    ITEM,
}

/** One list sort option; select it via its handler [id]. */
data class VaultSortItemSnapshot(
    val id: String,
    val kind: VaultSortItemKind,
    val title: String,
    val checked: Boolean,
)

enum class VaultListItemKind {
    /** A titled group header. */
    SECTION,

    /** An item row; the row's `secretId` is set. */
    ITEM,

    /** The "no items" placeholder. */
    NO_ITEMS,
}
