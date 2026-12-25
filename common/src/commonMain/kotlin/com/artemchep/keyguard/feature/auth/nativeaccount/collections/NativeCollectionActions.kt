// One file for what the screen of a collection changes: the dialogs of each change, and its answer.
@file:Suppress("TooManyFunctions")

package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.material.icons.outlined.PersonRemove
import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DCollection
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeAccountActions
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeChangeReview
import com.artemchep.keyguard.feature.auth.nativeaccount.ensureScreenOpen
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonDialogName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativePersonTitleName
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeRefusalMessage
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeRemovalTexts
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTitleName
import com.artemchep.keyguard.feature.auth.nativeaccount.reviewNativeChange
import com.artemchep.keyguard.feature.auth.nativeaccount.shortId
import com.artemchep.keyguard.feature.auth.nativeaccount.showNativeError
import com.artemchep.keyguard.feature.auth.nativeaccount.syncBefore
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_native_refused_no_account
import com.artemchep.keyguard.res.generic_list_separator
import com.artemchep.keyguard.res.generic_name
import com.artemchep.keyguard.res.native_access_change_levels
import com.artemchep.keyguard.res.native_access_change_title
import com.artemchep.keyguard.res.native_change_review_required_text
import com.artemchep.keyguard.res.native_collection_delete_irreversible_text
import com.artemchep.keyguard.res.native_collection_delete_items_plural
import com.artemchep.keyguard.res.native_collection_delete_items_trashed_plural
import com.artemchep.keyguard.res.native_collection_delete_may_keep
import com.artemchep.keyguard.res.native_collection_delete_title
import com.artemchep.keyguard.res.native_collection_delete_trashed_plural
import com.artemchep.keyguard.res.native_grant_level_edit
import com.artemchep.keyguard.res.native_grant_level_view
import com.artemchep.keyguard.res.native_person_no_access
import com.artemchep.keyguard.res.native_revoke_named_title
import com.artemchep.keyguard.res.rename
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource

/**
 * Reviews [change] and signs it with one approval, whichever grants the person has. One that
 * [takesAway] something waits for a sync first: what the person wrote until then still counts, and
 * the review shows how much of it this device holds.
 */
internal suspend fun RememberStateFlowScope.changeNativeAccess(
    changes: NativeCollectionChanges,
    change: NativeAccessChange,
    takesAway: Boolean,
) {
    if (takesAway && !syncBefore(changes, of = change.person)) return
    val actions = changes.actions
    val vector = if (change.level != null) Icons.Outlined.ManageAccounts else Icons.Outlined.PersonRemove
    reviewNativeChange(actions, vector) {
        val preview = nativeAccessPreview(actions, change) ?: return@reviewNativeChange null
        val names = changes.names().with(change.person, preview.personName)
        val removal = preview.removal
            ?.let { nativeRemovalTexts(it, names, actions.formatDate, titled = change.collection) }
            .orEmpty()
        NativeChangeReview(
            title = nativeAccessTitle(preview, names.people),
            sentences = listOfNotNull(nativeAccessLevels(preview)) + removal,
            action = NativeSigningAction.Access(change, preview.mark),
        ) { actions.host.changeAccess(actions.accountId, change, preview.mark, it) }
    }
}

private suspend fun RememberStateFlowScope.nativeAccessTitle(
    preview: NativeAccessPreview,
    people: List<NativePerson>,
): String {
    val change = preview.change
    val title = if (change.level != null) {
        Res.string.native_access_change_title
    } else {
        Res.string.native_revoke_named_title
    }
    return translate(
        title,
        nativeTitleName(preview.collectionName ?: shortId(change.collection), change.collection),
        nativePersonTitleName(people, change.person),
    )
}

/** The old level and the new one; null where the access ends, as the title says. */
private suspend fun RememberStateFlowScope.nativeAccessLevels(preview: NativeAccessPreview): String? {
    val level = preview.change.level ?: return null
    val old = when (preview.from) {
        null -> Res.string.native_person_no_access
        AccessLevel.View -> Res.string.native_grant_level_view
        else -> Res.string.native_grant_level_edit
    }
    val new = when (level) {
        GrantLevel.View -> Res.string.native_grant_level_view
        GrantLevel.Edit -> Res.string.native_grant_level_edit
    }
    return translate(Res.string.native_access_change_levels, translate(old), translate(new))
}

/** The preview of [change]; null where there is nothing to sign, its reason shown if it is refused. */
private suspend fun RememberStateFlowScope.nativeAccessPreview(
    actions: NativeAccountActions,
    change: NativeAccessChange,
): NativeAccessPreview? = when (val answer = bindOrMessage(actions.host.previewAccess(actions.accountId, change))) {
    is NativeAccessPreviewAnswer.Ready -> answer.preview
    is NativeAccessPreviewAnswer.Refused -> refused(nativeRefusalMessage(answer.reason))
    NativeAccessPreviewAnswer.NoAccount -> refused(Res.string.error_native_refused_no_account)
    NativeAccessPreviewAnswer.Unchanged, null -> null
}

/** Shows the [reason] there is no preview. */
private suspend fun RememberStateFlowScope.refused(reason: StringResource): Nothing? {
    showNativeError(reason)
    return null
}

/**
 * Reviews that the [collection] is deleted, and signs it with one approval. It waits for a sync
 * first, so that the review counts what the others added.
 */
internal suspend fun RememberStateFlowScope.deleteNativeCollection(
    changes: NativeCollectionChanges,
    collection: Id,
) {
    if (!syncBefore(changes, of = collection)) return
    val actions = changes.actions
    reviewNativeChange(actions, Icons.Outlined.Delete) {
        val preview = nativeDeletePreview(actions, collection) ?: return@reviewNativeChange null
        NativeChangeReview(
            title = translate(
                Res.string.native_collection_delete_title,
                nativeTitleName(preview.name ?: shortId(collection), collection),
            ),
            sentences = nativeDeleteTexts(preview, changes.names().people),
            action = NativeSigningAction.DeleteCollection(collection, preview.mark),
        ) { approval ->
            changes.deleting(
                actions.host.deleteCollection(actions.accountId, collection, preview.mark, approval),
            )
        }
    }
}

/** What goes with the collection of [preview], who may keep a copy of it, and that this is final. */
private suspend fun RememberStateFlowScope.nativeDeleteTexts(
    preview: NativeCollectionDeletePreview,
    people: List<NativePerson>,
): List<String> = buildList {
    val total = preview.items + preview.trashed
    val items = when (preview.trashed) {
        0 -> Res.plurals.native_collection_delete_items_plural
        total -> Res.plurals.native_collection_delete_trashed_plural
        else -> Res.plurals.native_collection_delete_items_trashed_plural
    }
    if (total > 0) this += translate(items, total, total, preview.trashed)
    if (preview.mayKeep.isNotEmpty()) {
        val names = preview.mayKeep
            .map { nativePersonDialogName(people, it) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .joinToString(translate(Res.string.generic_list_separator))
        this += translate(Res.string.native_collection_delete_may_keep, names)
    }
    this += translate(Res.string.native_collection_delete_irreversible_text)
}

/** The preview of the deletion of [collection]; null, its reason shown, where it is refused. */
private suspend fun RememberStateFlowScope.nativeDeletePreview(
    actions: NativeAccountActions,
    collection: Id,
): NativeCollectionDeletePreview? =
    when (val answer = bindOrMessage(actions.host.previewDelete(actions.accountId, collection))) {
        is NativeCollectionDeletePreviewAnswer.Ready -> answer.preview
        is NativeCollectionDeletePreviewAnswer.Refused -> refused(nativeRefusalMessage(answer.reason))
        NativeCollectionDeletePreviewAnswer.NoAccount -> refused(Res.string.error_native_refused_no_account)
        null -> null
    }

/**
 * Asks for another name of the [collection], as the screen shows it, and saves it: no approval.
 * Where it changed since, it asks again and shows the name as it is now.
 */
internal suspend fun RememberStateFlowScope.renameNativeCollection(
    changes: NativeCollectionChanges,
    collection: DCollection,
) {
    var row: DCollection? = collection
    while (row != null) {
        ensureScreenOpen()
        val name = newNativeName(changes.actions, row, changed = row !== collection) ?: return
        val error = changes.rename(row, name).attempt().bind().leftOrNull()
        if (error != null && error !is NativeItemChangedException) message(error)
        row = if (error is NativeItemChangedException) changes.collectionAfter(row) else null
    }
}

/** The name typed for the [collection], which may have [changed]; null where it is the same, or none. */
private suspend fun RememberStateFlowScope.newNativeName(
    actions: NativeAccountActions,
    collection: DCollection,
    changed: Boolean,
): String? {
    val name = awaitConfirmationDialog(
        confirmationRouteFactory = actions.confirmationRouteFactory,
        item = ConfirmationRoute.Args.Item.StringItem(
            key = "name",
            value = collection.name,
            title = translate(Res.string.generic_name),
            canBeEmpty = false,
        ),
        icon = icon(Icons.Outlined.Edit),
        title = translate(Res.string.rename),
        message = if (changed) translate(Res.string.native_change_review_required_text) else null,
    )
    return name?.trim()?.takeIf { it.isNotEmpty() && it != collection.name }
}

/** The row [old] became, once it is read; null where the collection is gone. */
private suspend fun NativeCollectionChanges.collectionAfter(old: DCollection): DCollection? = collections
    .map { list -> list.firstOrNull { it.id == old.id } }
    .first { it?.revision != old.revision }

/** What [io] gives; null, its error shown, where it fails. */
private suspend fun <T> RememberStateFlowScope.bindOrMessage(io: IO<T>): T? = io.attempt().bind().fold(
    ifLeft = {
        message(it)
        null
    },
    ifRight = { it },
)
