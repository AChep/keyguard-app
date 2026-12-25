package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmation
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.pairing.NATIVE_PERSON_NAME_LIMIT
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.continue_
import com.artemchep.keyguard.res.error_native_host_no_such_person
import com.artemchep.keyguard.res.error_native_person_name_too_long
import com.artemchep.keyguard.res.generic_name
import com.artemchep.keyguard.res.native_person_name_changed
import com.artemchep.keyguard.res.native_person_rename
import com.artemchep.keyguard.res.native_person_rename_confirm
import com.artemchep.keyguard.res.native_person_rename_self
import com.artemchep.keyguard.res.native_person_rename_self_text
import com.artemchep.keyguard.res.native_person_rename_text
import com.artemchep.keyguard.res.rename
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.first

private const val NAME_KEY = "name"

/** Both ways to name a person use the same protocol limit, measured after trimming. */
internal suspend fun RememberStateFlowScope.askNativePersonName(
    factory: ConfirmationRouteFactory,
    vector: ImageVector,
    title: String,
    value: String = "",
    message: String? = null,
): String? {
    val item = ConfirmationRoute.Args.Item.StringItem(
        key = NAME_KEY,
        title = translate(Res.string.generic_name),
        value = value,
        canBeEmpty = false,
        ephemeral = true,
    )
    val args = ConfirmationRoute.Args(
        icon = icon(vector),
        title = title,
        message = message,
        items = listOf(item),
        confirmLabel = translate(Res.string.continue_),
        validate = { fields ->
            val name = (fields[NAME_KEY] as? String).orEmpty().trim()
            if (name.encodeToByteArray().size > NATIVE_PERSON_NAME_LIMIT) {
                mapOf(NAME_KEY to Res.string.error_native_person_name_too_long.wrap())
            } else {
                emptyMap()
            }
        },
    )
    val result = awaitConfirmation(factory, args) as? ConfirmationResult.Confirm
    return (result?.data?.get(NAME_KEY) as? String)?.trim()?.takeIf { it.isNotEmpty() }
}

internal fun RememberStateFlowScope.nativeRenameItem(
    changes: NativeAccountChanges,
    person: NativePerson,
) = FlatItemAction(
    id = "rename",
    icon = Icons.Outlined.Edit,
    title = if (person.isOwn) Res.string.native_person_rename_self.wrap() else Res.string.rename.wrap(),
    onClick = onClick { changes.run { renameNativePerson(changes, person) } },
)

/** The draft belongs to the person ID. Never use a disambiguated display label as the name. */
private suspend fun RememberStateFlowScope.renameNativePerson(
    changes: NativeAccountChanges,
    person: NativePerson,
) {
    val actions = changes.actions
    val title = translate(if (person.isOwn) Res.string.native_person_rename_self else Res.string.native_person_rename)
    val audience = translate(
        if (person.isOwn) Res.string.native_person_rename_self_text else Res.string.native_person_rename_text,
    )
    var draft = person.name.orEmpty()
    while (true) {
        val people = actions.peopleNow.first().people
        ensureScreenOpen()
        val current = people.firstOrNull { it.id == person.id && it.active }
        val previous = current?.nameId ?: return showNativeError(Res.string.error_native_host_no_such_person)
        val shown = nativePersonDialogName(people, person.id)
        val changed = if (previous != person.nameId) {
            translate(Res.string.native_person_name_changed, shown)
        } else {
            null
        }
        draft = askNativePersonName(
            factory = actions.confirmationRouteFactory,
            vector = Icons.Outlined.Edit,
            title = title,
            value = draft,
            message = listOfNotNull(changed, audience).joinToString("\n\n"),
        )?.takeUnless { it == current.name?.trim() } ?: break
        val change = NativeSigningAction.Rename(person.id, previous, draft)
        val result = runNativeChange(
            accountId = actions.accountId,
            manager = actions.host.approvals,
            factory = actions.confirmationRouteFactory,
            title = title,
            action = change,
            icon = icon(Icons.Outlined.Edit),
            subtitle = translate(Res.string.native_person_rename_confirm, shown, draft),
        ) { actions.host.rename(actions.accountId, change, it) }
        if (result != null && result.getOrNull() != NativeHostAnswer.PlanChanged) return showAnswer(result)
    }
}
