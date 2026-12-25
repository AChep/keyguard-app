package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePersonAvatarIcon
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute.Args.Item
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.short
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.nativeaccount.account.AccessLevel
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingOptions
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.continue_
import com.artemchep.keyguard.res.error_native_host_action_unavailable
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.generic_name
import com.artemchep.keyguard.res.native_collection_new_title
import com.artemchep.keyguard.res.native_grant_level_edit
import com.artemchep.keyguard.res.native_grant_level_view
import com.artemchep.keyguard.res.native_grant_named_title
import com.artemchep.keyguard.res.native_grant_title
import com.artemchep.keyguard.res.native_person_no_access
import com.artemchep.keyguard.res.native_person_unnamed
import com.artemchep.keyguard.res.native_share_already_can_edit_all
import com.artemchep.keyguard.res.native_share_choose_collection
import com.artemchep.keyguard.res.native_share_choose_person
import com.artemchep.keyguard.res.native_share_collection_limit_reached
import com.artemchep.keyguard.res.native_share_everyone
import com.artemchep.keyguard.res.native_share_selection_changed
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import com.artemchep.keyguard.ui.icons.icon
import org.jetbrains.compose.resources.StringResource

private const val UNCHANGED = "unchanged"

private class AccessDraft {
    var name: String? = null
    var grants = emptyMap<Id, GrantLevel>()

    fun update(
        options: NativeSharingOptions,
        fields: Map<String, Any?>,
    ) {
        name = (fields["name"] as? String)?.trim()
        grants = options.rows.mapNotNull { row ->
            val choice = GrantLevel.entries.firstOrNull { it.name == fields[row.id.toString()] }
            choice?.takeIf(row::allows)?.let { row.id to it }
        }.toMap()
    }
}

/**
 * Asks who is given access to what, one row for each choice [subject] leaves open, and signs it with
 * one approval. Where the account changed since, or refuses it, the dialog shows again with the
 * same choices.
 */
@Suppress("ReturnCount") // Nothing to choose from, nothing chosen, or an answer.
internal suspend fun RememberStateFlowScope.editNativeAccess(
    accountId: String,
    host: NativeHostStatements,
    factory: ConfirmationRouteFactory,
    subject: NativeSharingSubject,
) {
    val draft = AccessDraft()
    val choose = TextHolder.Value(translate(subject.choose))
    var error: String? = null
    while (true) {
        val options = host.sharingOptions(accountId, subject).bind()
            ?: return showNativeError(Res.string.error_native_host_action_unavailable)
        val nothing = options.nothingToGive()
        if (nothing != null) {
            message(ToastMessage(title = translate(nothing)))
            return
        }
        val title = accessTitle(options)
        val subtitle = options.guest?.let { id ->
            accessLabel(id, options.guestName?.let(::cutNativeName))
        }
        val vector = if (subject is NativeSharingSubject.Collection) {
            Icons.Outlined.PersonAdd
        } else {
            Icons.Outlined.KeyguardCollection
        }
        val review = ConfirmationRoute.Args(
            title = title,
            icon = icon(vector),
            subtitle = subtitle,
            message = error,
            items = accessFields(options, draft),
            lazyItems = options.offered.size > 16,
            confirmLabel = translate(Res.string.continue_),
            validate = { values ->
                if (options.validSelection(values)) emptyMap() else mapOf("selection" to choose)
            },
        )
        ensureScreenOpen()
        val result = awaitConfirmation(factory, review) as? ConfirmationResult.Confirm ?: return
        draft.update(options, result.data)
        val action = NativeSigningAction.Share(options.plan(draft.name, draft.grants))
        val answer = runNativeChange(
            accountId,
            host.approvals,
            factory,
            title,
            action,
            icon = icon(vector),
            subtitle = subtitle,
        ) { host.share(action.plan, it) }
        error = when (val result = answer?.getOrNull()) {
            NativeHostAnswer.PlanChanged -> translate(Res.string.native_share_selection_changed)
            is NativeHostAnswer.Refused -> translate(requireNotNull(nativeHostAnswerMessage(result)))
            else -> if (answer == null) null else return showAnswer(answer)
        }
    }
}

/** What to do where nothing is selected. */
private val NativeSharingSubject.choose: StringResource
    get() = when (this) {
        is NativeSharingSubject.Collection -> Res.string.native_share_choose_person

        // A new collection is shared with nobody as well.
        is NativeSharingSubject.Guest, NativeSharingSubject.NewCollection -> Res.string.native_share_choose_collection
    }

private suspend fun RememberStateFlowScope.accessTitle(options: NativeSharingOptions): String =
    when (val subject = options.subject) {
        NativeSharingSubject.NewCollection -> translate(Res.string.native_collection_new_title)

        is NativeSharingSubject.Guest -> translate(Res.string.native_grant_title)

        is NativeSharingSubject.Collection -> {
            val id = subject.collection
            translate(Res.string.native_grant_named_title, nativeTitleName(options.subjectName ?: shortId(id), id))
        }
    }

/** Why there is nothing to choose; null where there is. */
private fun NativeSharingOptions.nothingToGive(): StringResource? = when (subject) {
    NativeSharingSubject.NewCollection -> Res.string.native_share_collection_limit_reached.takeIf { full }

    is NativeSharingSubject.Guest ->
        Res.string.native_share_already_can_edit_all.takeIf { offered.none { it.allows(GrantLevel.Edit) } }

    is NativeSharingSubject.Collection -> Res.string.native_share_everyone.takeIf { offered.isEmpty() }
}

/** The rows of the dialog. The level of a person who can read the collection changes on its screen. */
private val NativeSharingOptions.offered: List<NativeSharingOptions.Row>
    get() = if (subject is NativeSharingSubject.Collection) rows.filter { it.access == null } else rows

// A new collection needs only a name, validated by its text field. The others need a selected level.
private fun NativeSharingOptions.validSelection(values: Map<String, Any?>): Boolean =
    subject == NativeSharingSubject.NewCollection || offered.any { row ->
        GrantLevel.entries.any { row.allows(it) && it.name == values[row.id.toString()] }
    }

private suspend fun RememberStateFlowScope.accessLabel(
    id: Id,
    name: String?,
    unique: Boolean = false,
): String = when {
    name == null -> shortId(id)
    unique -> name
    else -> translate(Res.string.generic_detail_pair, name, shortId(id))
}

private suspend fun RememberStateFlowScope.accessFields(
    options: NativeSharingOptions,
    draft: AccessDraft,
): List<Item<Any?>> = buildList {
    if (options.subject == NativeSharingSubject.NewCollection) {
        add(
            Item.StringItem(
                "name",
                value = draft.name.orEmpty(),
                title = translate(Res.string.generic_name),
                canBeEmpty = false,
            ),
        )
    }
    val view = translate(Res.string.native_grant_level_view)
    val edit = translate(Res.string.native_grant_level_edit)
    val none = translate(Res.string.native_person_no_access)
    // The rows are people, unless one of them is given access.
    val people = options.guest == null
    val names = options.rows.associate { row ->
        row.id to (row.name ?: if (people) translate(Res.string.native_person_unnamed) else null)
    }
    val duplicates = names.values.groupingBy { it }.eachCount()
    options.offered.sortedWith(compareBy(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.name }).forEach { row ->
        val name = names[row.id]
        val label = accessLabel(row.id, name, unique = duplicates[name] == 1)
        val previous = draft.grants[row.id]?.takeIf(row::allows)
        val current = when (row.access) {
            null -> none
            AccessLevel.View -> view
            else -> edit
        }
        val initials = VaultItemIcon.TextIcon.short(name ?: label).text
        add(
            Item.EnumItem(
                key = row.id.toString(),
                title = label,
                leading = if (people) {
                    { NativePersonAvatarIcon(initials, row.id.toString(), true) }
                } else {
                    null
                },
                value = previous?.name ?: UNCHANGED,
                // No access is no choice yet; the access they already have is one.
                menu = Item.EnumItem.Menu(emptyKey = UNCHANGED.takeIf { row.access == null }),
                items = buildList {
                    add(Item.EnumItem.Item(UNCHANGED, title = current))
                    if (row.allows(GrantLevel.View)) add(Item.EnumItem.Item(GrantLevel.View.name, title = view))
                    if (row.allows(GrantLevel.Edit)) add(Item.EnumItem.Item(GrantLevel.Edit.name, title = edit))
                },
            ),
        )
    }
}
