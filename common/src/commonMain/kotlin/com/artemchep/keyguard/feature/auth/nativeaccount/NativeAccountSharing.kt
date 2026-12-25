// One file for the sharing of a native account on its screen: its rows, dialogs and answers.
@file:Suppress("TooManyFunctions")

package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PersonAdd
import arrow.core.Either
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.util.asCodePointsSequence
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.AccountItemIds
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativeAccountPeopleRoute
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePeopleStack
import com.artemchep.keyguard.feature.auth.nativeaccount.people.nativePersonAvatar
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.StatementRefusal
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSharingSubject
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.people.NativePeopleNow
import com.artemchep.keyguard.provider.nativeaccount.people.NativePerson
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.app_password
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.error_native_host_access_revoked
import com.artemchep.keyguard.res.error_native_host_access_target_removed
import com.artemchep.keyguard.res.error_native_host_action_unavailable
import com.artemchep.keyguard.res.error_native_host_cuts_itself
import com.artemchep.keyguard.res.error_native_host_is_host
import com.artemchep.keyguard.res.error_native_host_lost_on_itself
import com.artemchep.keyguard.res.error_native_host_no_such_collection
import com.artemchep.keyguard.res.error_native_host_no_such_device
import com.artemchep.keyguard.res.error_native_host_no_such_person
import com.artemchep.keyguard.res.error_native_host_owner_required
import com.artemchep.keyguard.res.error_native_host_person_key_unknown
import com.artemchep.keyguard.res.error_native_host_plan_changed
import com.artemchep.keyguard.res.error_native_host_private
import com.artemchep.keyguard.res.error_native_host_signer_not_host
import com.artemchep.keyguard.res.error_native_host_unusable_key
import com.artemchep.keyguard.res.error_native_person_name_too_long
import com.artemchep.keyguard.res.error_native_refused_change_too_large
import com.artemchep.keyguard.res.error_native_refused_no_account
import com.artemchep.keyguard.res.error_native_refused_not_enrolled
import com.artemchep.keyguard.res.error_native_refused_stopped
import com.artemchep.keyguard.res.error_native_refused_too_old
import com.artemchep.keyguard.res.generic_detail_pair
import com.artemchep.keyguard.res.native_pair_invite_title
import com.artemchep.keyguard.res.native_people_count_plural
import com.artemchep.keyguard.res.native_people_you
import com.artemchep.keyguard.res.native_person_unnamed
import com.artemchep.keyguard.res.native_removal_pending
import com.artemchep.keyguard.ui.icons.ChevronIcon
import com.artemchep.keyguard.ui.icons.KeyguardCollection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.StringResource

/** The key of the app password in the dialogs of the host's commands. */
internal const val NATIVE_HOST_PASSWORD_KEY = "app_password"

/**
 * The people a native account's screen lists: only on this device, by its
 * [token], an active device of the host of a shareable account, by the [people] the device knows;
 * nobody on a private account, on a guest's device, or on a device of the host that was removed.
 * They are the active ones, in the people screen's order.
 */
internal fun nativeSharingPeople(
    token: NativeAccountToken?,
    people: List<NativePerson>,
): List<NativePerson> = if (nativeHosts(token, people)) {
    nativePeopleInOrder(people).filter { it.active }
} else {
    emptyList()
}

/**
 * This device, by its [token], is an active device of the host of a shareable account, by the
 * [people] it knows: only there are the account's sharing and its people shown. Not on a private
 * account, on a guest's device, or on a device of the host that was removed.
 */
internal fun nativeHosts(
    token: NativeAccountToken?,
    people: List<NativePerson>,
): Boolean {
    val device = token?.device
        ?.takeIf { token.type == NativeAccountToken.Type.Shareable }
        ?.let(Id::parseHex)
    val own = people.firstOrNull { it.isOwn }
    return device != null && own != null && own.isHost &&
        own.devices.any { it.id == device && it.active }
}

/** The [people] in the order the screens list them: this device's person first, then the others by name, then by id. */
internal fun nativePeopleInOrder(people: List<NativePerson>): List<NativePerson> = people.sortedWith(
    compareBy<NativePerson> { !it.isOwn }
        .thenBy(nullsLast(String.CASE_INSENSITIVE_ORDER)) { it.name }
        .thenBy { it.id },
)

/** What a screen calls [person]: their name, else that they have none. */
internal suspend fun RememberStateFlowScope.nativePersonName(person: NativePerson): String =
    person.name ?: translate(Res.string.native_person_unnamed)

/**
 * Append a [shortId] to duplicate names. Review also shows changes from removed people,
 * while sharing and access controls only distinguish active people.
 */
internal suspend fun RememberStateFlowScope.nativeShownNames(
    people: List<NativePerson>,
    includeRemoved: Boolean = false,
): Map<Id, String> {
    val names = people
        .filter { includeRemoved || it.active }
        .map { it to nativePersonName(it) }
    val counts = names.groupingBy { (_, name) -> name }.eachCount()
    return names.associate { (person, name) ->
        // "You" already tells this device's person apart.
        val unique = person.isOwn || counts[name] == 1
        person.id to if (unique) name else translate(Res.string.generic_detail_pair, name, shortId(person.id))
    }
}

/** What a dialog calls the person [id]: as [nativeShownNames], and their name alone once they are not active. */
internal suspend fun RememberStateFlowScope.nativePersonDialogName(
    people: List<NativePerson>,
    id: Id,
): String = nativeShownNames(people)[id]
    ?: people.firstOrNull { it.id == id }?.name
    ?: translate(Res.string.native_person_unnamed)

/** How much of a name the title of a dialog shows, in characters. */
private const val TITLE_NAME_MAX = 60

/**
 * The [name] as the title of a dialog shows it: on one line, and cut where it is long, as a title
 * does not scroll and would push the text below it away.
 */
internal fun cutNativeName(name: String): String {
    val characters = name
        // Any whitespace that is not a space breaks the line.
        .map { if (it.isWhitespace() && it.category != CharCategory.SPACE_SEPARATOR) ' ' else it }
        .joinToString(separator = "")
        .asCodePointsSequence()
        .toList()
    val shown = characters.take(TITLE_NAME_MAX).joinToString(separator = "")
    return if (characters.size > TITLE_NAME_MAX) shown.trimEnd() + "…" else shown
}

/**
 * What the title of a dialog calls the person or the collection [id]: its [name], as
 * [cutNativeName]. One that was cut has its [shortId] after it, as another can start the same.
 */
internal suspend fun RememberStateFlowScope.nativeTitleName(
    name: String,
    id: Id,
): String {
    val shown = cutNativeName(name)
    return if (shown == name) name else translate(Res.string.generic_detail_pair, shown, shortId(id))
}

/** What the title of a dialog calls the person [id]: as [nativePersonDialogName]; a long name as [nativeTitleName]. */
internal suspend fun RememberStateFlowScope.nativePersonTitleName(
    people: List<NativePerson>,
    id: Id,
): String {
    val name = people.firstOrNull { it.id == id }?.name.orEmpty()
    val shown = nativeTitleName(name, id)
    return if (shown == name) nativePersonDialogName(people, id) else shown
}

/**
 * The row of the [nativeSharingPeople] of the native account [accountId], as its token and its
 * [people] change. Empty where the account is not a shareable native one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun RememberStateFlowScope.nativeSharingItemsFlow(
    accountId: String,
    tokenFlow: Flow<NativeAccountToken?>,
    people: Flow<NativePeopleNow>,
): Flow<List<VaultViewItem>> = tokenFlow
    .map { token -> token?.takeIf { it.type == NativeAccountToken.Type.Shareable } }
    .distinctUntilChanged()
    .flatMapLatest { token ->
        // A private account's people are not read.
        if (token == null) return@flatMapLatest flowOf(emptyList())
        people.map { now ->
            val shown = nativeSharingPeople(token, now.people)
            if (shown.isEmpty()) emptyList() else listOf(nativePeopleItem(shown, accountId))
        }
    }

/**
 * The one row of the [people], which opens their screen: how many are active, you included; their
 * names, yours first as "You"; and their avatars.
 */
private suspend fun RememberStateFlowScope.nativePeopleItem(
    people: List<NativePerson>,
    accountId: String,
): VaultViewItem.Action {
    val avatars = people.map { person -> nativePersonAvatar(person, nativePersonName(person)) }
    val names = people.map { person ->
        if (person.isOwn) translate(Res.string.native_people_you) else nativePersonName(person)
    }
    return VaultViewItem.Action(
        id = AccountItemIds.NATIVE_PEOPLE,
        title = translate(Res.plurals.native_people_count_plural, people.size, people.size),
        text = nativeNamesText(names),
        leading = {
            NativePeopleStack(
                avatars = avatars,
            )
        },
        trailing = { ChevronIcon() },
        onClick = {
            val route = NativeAccountPeopleRoute(accountId)
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )
}

/** The app password, which a host's command needs; kept only in the live dialog. */
internal suspend fun RememberStateFlowScope.nativeHostPasswordItem() = ConfirmationRoute.Args.Item.StringItem(
    key = NATIVE_HOST_PASSWORD_KEY,
    title = translate(Res.string.app_password),
    type = ConfirmationRoute.Args.Item.StringItem.Type.Password,
    canBeEmpty = false,
    ephemeral = true,
)

internal suspend fun RememberStateFlowScope.createNativeCollection(
    accountId: String,
    host: NativeHostStatements,
    confirmationRouteFactory: ConfirmationRouteFactory,
) = editNativeAccess(accountId, host, confirmationRouteFactory, NativeSharingSubject.NewCollection)

/** Asks for the person's name, and opens the pairing that invites them into the account [accountId]. */
internal suspend fun RememberStateFlowScope.inviteNativePerson(
    accountId: String,
    confirmationRouteFactory: ConfirmationRouteFactory,
) {
    val name = askNativePersonName(
        factory = confirmationRouteFactory,
        vector = Icons.Outlined.PersonAdd,
        title = translate(Res.string.native_pair_invite_title),
    ) ?: return
    val route = NativeAccountPairRoute(accountId, invitee = name)
    navigate(NavigationIntent.NavigateToRoute(route))
}

internal suspend fun RememberStateFlowScope.grantNativeAccess(
    accountId: String,
    person: Id,
    host: NativeHostStatements,
    confirmationRouteFactory: ConfirmationRouteFactory,
) = editNativeAccess(accountId, host, confirmationRouteFactory, NativeSharingSubject.Guest(person))

/** Shows the [result] of a host's command where it is not a success: the list changes on one. */
internal suspend fun RememberStateFlowScope.showAnswer(result: Either<Throwable, NativeHostAnswer>) {
    result.fold(
        ifLeft = { message(it) },
        ifRight = { answer ->
            val res = nativeHostAnswerMessage(answer) ?: return@fold
            message(ToastMessage(type = ToastMessage.Type.ERROR, title = translate(res)))
        },
    )
}

/** What the screen says of a host's command's [answer]; null for a success. */
internal fun nativeHostAnswerMessage(answer: NativeHostAnswer): StringResource? = when (answer) {
    is NativeHostAnswer.Signed -> null

    NativeHostAnswer.WrongPassword -> Res.string.error_incorrect_password

    NativeHostAnswer.NoAccount -> Res.string.error_native_refused_no_account

    is NativeHostAnswer.Refused -> answer.reason?.let(::nativeRefusalMessage)
        ?: Res.string.error_native_host_action_unavailable

    // Only a purge names rows that changed.
    is NativeHostAnswer.Changed -> Res.string.error_native_host_action_unavailable

    // A removal's plan that changed is shown again where it was confirmed; this is the fallback.
    NativeHostAnswer.PlanChanged -> Res.string.error_native_host_plan_changed

    NativeHostAnswer.CutsItself -> Res.string.error_native_host_cuts_itself
}

/** A sentence for each reason a collection's making, a grant, a removal or a `rekey` is refused for. */
@Suppress("CyclomaticComplexMethod") // One sentence for each reason.
internal fun nativeRefusalMessage(reason: StatementRefusal): StringResource = when (reason) {
    StatementRefusal.NotEnrolled -> Res.string.error_native_refused_not_enrolled

    StatementRefusal.Stopped -> Res.string.error_native_refused_stopped

    StatementRefusal.NotHost -> Res.string.error_native_host_owner_required

    StatementRefusal.PrivateAccount -> Res.string.error_native_host_private

    StatementRefusal.NoSuchCollection -> Res.string.error_native_host_no_such_collection

    StatementRefusal.NoSuchPerson -> Res.string.error_native_host_no_such_person

    StatementRefusal.IsHost -> Res.string.error_native_host_is_host

    StatementRefusal.GivesNothing -> Res.string.error_native_host_access_target_removed

    StatementRefusal.PersonKeyUnknown -> Res.string.error_native_host_person_key_unknown

    StatementRefusal.SignerNotHost -> Res.string.error_native_host_signer_not_host

    StatementRefusal.UnusableKey -> Res.string.error_native_host_unusable_key

    StatementRefusal.PendingCut -> Res.string.native_removal_pending

    StatementRefusal.TooLarge -> Res.string.error_native_refused_change_too_large

    StatementRefusal.NoSuchDevice -> Res.string.error_native_host_no_such_device

    StatementRefusal.LostOnItself -> Res.string.error_native_host_lost_on_itself

    StatementRefusal.NoSuchGrant -> Res.string.error_native_host_access_revoked

    StatementRefusal.NameTooLong -> Res.string.error_native_person_name_too_long

    // Only a purge names these.
    StatementRefusal.Empty,
    StatementRefusal.ItemId,
    StatementRefusal.CollectionItem,
    // Only a new account's `deviceAdd` carries a label: not a command of this screen.
    StatementRefusal.LabelTooLong,
    // This build signs no `settings`: no command of the app raises the minimum.
    StatementRefusal.VersionNotImplemented,
    StatementRefusal.VersionNotAbove,
    -> Res.string.error_native_host_action_unavailable

    // This version of the app is too old for the account: it signs nothing.
    StatementRefusal.BelowMinimum -> Res.string.error_native_refused_too_old
}
