package com.artemchep.keyguard.feature.auth.nativeaccount.icon

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.model.icon.AccountIcons
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.service.file.deleteDroppedCopy
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.ensureScreenOpen
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeHosts
import com.artemchep.keyguard.feature.auth.nativeaccount.nativeTokenFlow
import com.artemchep.keyguard.feature.auth.nativeaccount.runNativeChange
import com.artemchep.keyguard.feature.auth.nativeaccount.showAnswer
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.FilePickerResult
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.platform.icon.readIconPng
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.people.NativeAccountPeople
import com.artemchep.keyguard.provider.nativeaccount.save.NativeAccountSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSave
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.save.requireSaved
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.entry_icon_invalid_image
import com.artemchep.keyguard.res.error_native_host_plan_changed
import com.artemchep.keyguard.res.native_icon_publish
import com.artemchep.keyguard.res.native_icon_remove_shared
import com.artemchep.keyguard.res.native_icon_shared_hint
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.koinInject

@Composable
internal fun produceNativeIconState(
    accountId: AccountId,
    db: VaultDatabaseManager = koinInject(),
    people: NativeAccountPeople = koinInject(),
    profiles: GetProfiles = koinInject(),
    files: FileService = koinInject(),
    save: NativeAccountSave = koinInject(),
    host: NativeHostStatements = koinInject(),
    confirmations: ConfirmationRouteFactory = koinInject(),
): NativeIconState? = produceScreenState(
    key = "native_account_icon",
    args = arrayOf(accountId),
    initial = null,
) {
    val editor = IconEditor(this, accountId.id, files, save, host, confirmations)
    combine(
        db.nativeTokenFlow(accountId.id),
        people.peopleNow(accountId.id),
        profiles(),
        editor.change,
        editor.busy,
    ) { token, now, list, change, busy ->
        val icons = list.firstOrNull { it.accountId == accountId.id }?.accountIcons
        val active = now.thisDevice?.let { !it.stopped && !it.belowMinimum } == true
        if (icons == null || token == null || !active) {
            navigatePopSelf()
            return@combine null
        }
        editor.state(icons, nativeHosts(token, now.people), change, busy)
    }.filterNotNull()
}

/** Keep the original selection even if sync changes what is underneath the preview. */
internal class IconEdit(
    val audience: IconAudience,
    val png: String?,
    val original: AccountIcons,
) {
    fun isCurrent(icons: AccountIcons): Boolean = when (audience) {
        IconAudience.Personal -> original.personal == icons.personal
        IconAudience.Shared -> original.sharedRevision == icons.sharedRevision
    }
}

internal fun AccountIcons.editIcon(
    audience: IconAudience,
    png: String?,
): IconEdit? = if (matchesIcon(audience, png)) null else IconEdit(audience, png, this)

private fun AccountIcons.matchesIcon(
    audience: IconAudience,
    png: String?,
): Boolean = when (audience) {
    IconAudience.Personal -> png == personal
    IconAudience.Shared -> !sharedMissing && png == shared
}

/** A preview is only held by this dialog. An approval covers the exact shared image and revision. */
internal class IconEditor(
    private val scope: RememberStateFlowScope,
    private val accountId: String,
    private val files: FileService,
    private val writer: NativeAccountSave,
    private val host: NativeHostStatements,
    private val confirmations: ConfirmationRouteFactory,
    private val platform: Platform = CurrentPlatform,
) {
    val change = MutableStateFlow<IconEdit?>(null)
    val busy = MutableStateFlow(false)
    private val picker = EventFlow<FilePickerIntent<*>>()
    private val selection = MutableStateFlow<Any?>(null)
    private val latest = MutableStateFlow(AccountIcons())

    fun state(
        icons: AccountIcons,
        owner: Boolean,
        edit: IconEdit?,
        working: Boolean,
    ): NativeIconState {
        latest.value = icons
        // Sync can complete the edit while a replacement picker is open. Only a user
        // action invalidates that picker. Its result still uses the original revision.
        val draft = edit?.takeUnless {
            !working && icons.matchesIcon(it.audience, it.png) && change.compareAndSet(it, null)
        }
        val original = draft?.original ?: icons
        val preview = when (draft?.audience) {
            IconAudience.Personal -> icons.copy(personal = draft.png)
            IconAudience.Shared -> icons.copy(shared = draft.png, sharedMissing = false)
            null -> icons
        }
        fun current() = !busy.value && change.value === draft
        fun act(block: () -> Unit) {
            if (!current()) return
            selection.value = null
            block()
        }
        return NativeIconState(
            icons = preview,
            owner = owner,
            pending = draft?.audience,
            busy = working,
            picker = picker,
            choose = { if (current()) choose(it, original) },
            remove = { act { change.value = original.editIcon(it, null) } },
            save = draft?.let { { act { launch { commit(it, icons, owner) } } } },
            cancel = { act { if (draft == null) scope.navigatePopSelf() else change.value = null } },
        )
    }

    private fun launch(block: suspend () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        scope.screenScope.launch {
            runCatchingNonFatal { block() }.onFailure { scope.message(it) }
        }.invokeOnCompletion { busy.value = false }
    }

    private fun choose(
        audience: IconAudience,
        original: AccountIcons,
    ) {
        // Mobile launchers have a single result callback. Desktop opens independent
        // dialogs and need not call back on cancellation, so only the latest pick wins.
        val request = Any()
        if (platform is Platform.Mobile) {
            if (!selection.compareAndSet(null, request)) return
        } else {
            selection.value = request
        }
        picker.emit(
            FilePickerIntent.OpenDocument(mimeTypes = FilePickerIntent.mimeTypesIcon) { info ->
                if (info == null) {
                    selection.compareAndSet(request, null)
                } else if (selection.value === request) {
                    launch { picked(request, audience, original, info) }
                } else {
                    scope.screenScope.launch { files.deleteDroppedCopy(info.uri.toString()) }
                }
            },
        )
    }

    private suspend fun picked(
        request: Any,
        audience: IconAudience,
        original: AccountIcons,
        info: FilePickerResult,
    ) {
        val png = files.readIconPng(info)
        if (!selection.compareAndSet(request, null)) return
        if (png == null) return showError(Res.string.entry_icon_invalid_image)
        val icons = latest.value
        val edit = IconEdit(audience, png, original)
        when {
            icons.matchesIcon(audience, png) -> change.value = null
            !edit.isCurrent(icons) -> conflict()
            else -> change.value = edit
        }
    }

    private suspend fun conflict() {
        change.value = null
        showError(Res.string.error_native_host_plan_changed)
    }

    private suspend fun showError(res: StringResource) {
        scope.message(ToastMessage(type = ToastMessage.Type.ERROR, title = scope.translate(res)))
    }

    private suspend fun commit(
        edit: IconEdit,
        icons: AccountIcons,
        owner: Boolean,
    ) = with(scope) {
        ensureScreenOpen()
        if (change.value !== edit) return@with
        if (!edit.isCurrent(icons) || (edit.audience == IconAudience.Shared && !owner)) return@with conflict()
        when (edit.audience) {
            IconAudience.Personal -> {
                val update = NativeChange.PersonalIcon(edit.png, edit.original.personal)
                val answer = writer(accountId, NativeSave(listOf(update))).bind()
                if (answer is NativeSaveAnswer.HandedBack) return@with conflict()
                answer.requireSaved()
                navigatePopSelf()
            }

            IconAudience.Shared -> {
                val action = NativeSigningAction.VaultIcon(edit.original.sharedRevision, edit.png)
                val title = if (edit.png == null) {
                    Res.string.native_icon_remove_shared
                } else {
                    Res.string.native_icon_publish
                }
                val result = runNativeChange(
                    accountId = accountId,
                    manager = host.approvals,
                    factory = confirmations,
                    title = translate(title),
                    action = action,
                    icon = icon(Icons.Outlined.Image),
                    subtitle = edit.png?.let { translate(Res.string.native_icon_shared_hint) },
                ) { host.vaultIcon(accountId, action, it) } ?: return@with
                val answer = result.getOrNull()
                if (answer is NativeHostAnswer.PlanChanged) change.value = null
                if (answer is NativeHostAnswer.Signed) navigatePopSelf() else showAnswer(result)
            }
        }
    }
}
