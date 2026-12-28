package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.URL_PEER_TO_PEER_ACCOUNTS
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.usecase.AddNativeAccount
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetKeyguardNetworkSettings
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.feature.auth.common.SwitchFieldModel
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.validatedTitle
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.addnative_private_header_title
import com.artemchep.keyguard.res.addnative_shared_header_title
import com.artemchep.keyguard.res.native_pair_recover_title
import com.artemchep.keyguard.res.native_recovery_code_title
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope

@Composable
fun produceNativeAccountAddScreenState(type: NativeAccountToken.Type): Loadable<NativeAccountAddState> =
    with(currentKoinScope()) {
        val addNativeAccount = get<AddNativeAccount>()
        val confirmationRouteFactory = get<ConfirmationRouteFactory>()
        val confirmAccessByPassword = get<ConfirmAccessByPasswordUseCase>()
        val getNetworkSettings = getOrNull<GetKeyguardNetworkSettings>()
        produceScreenState(
            initial = Loadable.Loading,
            key = "native_account_add:$type",
            args = arrayOf(
                type,
                addNativeAccount,
                confirmationRouteFactory,
                confirmAccessByPassword,
                getNetworkSettings,
            ),
        ) {
            nativeAccountAddStateProducer(
                type = type,
                addNativeAccount = addNativeAccount,
                confirmationRouteFactory = confirmationRouteFactory,
                confirmAccessByPassword = confirmAccessByPassword,
                getNetworkSettings = getNetworkSettings,
            )
        }
    }

/**
 * Makes a native account of the [type]. Only a shareable account has invites
 * and recovery kits, so only it offers to join by one.
 * Relay storage starts as linked devices have it on this device ([getNetworkSettings]).
 */
suspend fun RememberStateFlowScope.nativeAccountAddStateProducer(
    type: NativeAccountToken.Type,
    addNativeAccount: AddNativeAccount,
    confirmationRouteFactory: ConfirmationRouteFactory,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
    getNetworkSettings: GetKeyguardNetworkSettings? = null,
): Flow<Loadable<NativeAccountAddState>> {
    val actionExecutor = screenExecutor()

    // The account is on another device, or the person was invited to one: this one reads its code.
    fun onJoin(invited: Boolean) {
        val route = NativeAccountPairRoute(accountId = null, invited = invited, addScreenId = screenId)
        navigate(NavigationIntent.NavigateToRoute(route))
    }

    // The person recovers with their kit: its code, typed into a dialog that keeps it nowhere, goes to
    // the pairing's screen in memory only, which wipes it once it goes.
    suspend fun onRecover() {
        val typed = awaitConfirmationDialog(
            confirmationRouteFactory = confirmationRouteFactory,
            item = nativeTypedKitItem(),
            icon = icon(Icons.Outlined.Key),
            title = translate(Res.string.native_pair_recover_title),
        ) ?: return
        val kit = NativeTypedKit(typed.toCharArray())
        val route = NativeAccountPairRoute(accountId = null, kit = kit, addScreenId = screenId)
        navigate(NavigationIntent.NavigateToRoute(route))
    }

    fun onGuide() {
        navigate(NavigationIntent.NavigateToBrowser(url = URL_PEER_TO_PEER_ACCOUNTS))
    }

    suspend fun onAdd(
        name: String,
        relayStorage: Boolean,
    ) {
        // The app password wraps the person's signing seed.
        val password = awaitKeyguardAuthorityPassword(
            confirmationRouteFactory = confirmationRouteFactory,
            confirmAccessByPassword = confirmAccessByPassword,
            icon = icon(Icons.Outlined.Devices),
            title = when (type) {
                NativeAccountToken.Type.Private -> Res.string.addnative_private_header_title
                NativeAccountToken.Type.Shareable -> Res.string.addnative_shared_header_title
            },
        ) ?: return
        val params = AddNativeAccountParams(
            name = name,
            password = password,
            type = type,
            relayStorage = relayStorage,
        )
        val io = addNativeAccount(params)
            .effectTap {
                screenScope.launch { navigatePopSelf() }
            }
        actionExecutor.execute(io)
    }

    val nameHandle = textFieldHandle("name")
    val nameFlow = nameHandle.sink
        .map { cell ->
            cell to validatedTitle(cell.text)
        }
    val linkedDevicesStorage = getNetworkSettings
        ?.invoke(P2pGroupId.AppLink)
        ?.first()
        ?.relayStorage
        ?: true
    val relayStorageSink = mutablePersistedFlow("relay_storage") { linkedDevicesStorage }
    val shareable = type == NativeAccountToken.Type.Shareable
    return combine(
        nameFlow,
        relayStorageSink,
        actionExecutor.isExecutingFlow,
    ) { (cell, nameValidated), relayStorage, isLoading ->
        val name = (nameValidated as? Validated.Success)?.model
        val canJoinShared = shareable && !isLoading
        val state = NativeAccountAddState(
            name = TextFieldModel(
                text = cell.text,
                textRevision = cell.revision,
                error = (nameValidated as? Validated.Failure)?.error
                    ?.takeUnless { cell.text.isEmpty() },
                onChange = nameHandle::onChange,
                onSetText = nameHandle::setText,
            ),
            relayStorage = SwitchFieldModel(
                checked = relayStorage,
                onChange = { checked: Boolean -> relayStorageSink.value = checked }.takeUnless { isLoading },
            ),
            isLoading = isLoading,
            onAddClick = if (name != null && !isLoading) {
                onClick {
                    onAdd(name, relayStorage)
                }
            } else {
                null
            },
            onJoinClick = { onJoin(invited = false) }.takeUnless { isLoading },
            onJoinInvitedClick = { onJoin(invited = true) }.takeIf { canJoinShared },
            onRecoverClick = onClick { onRecover() }.takeIf { canJoinShared },
            onGuideClick = ::onGuide,
        )
        Loadable.Ok(state)
    }
}

/** The code of a recovery kit as the person types it: kept only in the live dialog. */
internal suspend fun RememberStateFlowScope.nativeTypedKitItem() = ConfirmationRoute.Args.Item.StringItem(
    key = NATIVE_TYPED_KIT_KEY,
    title = translate(Res.string.native_recovery_code_title),
    type = ConfirmationRoute.Args.Item.StringItem.Type.Token,
    canBeEmpty = false,
    ephemeral = true,
)

/** The key of a recovery kit's code in the dialog it is typed into. */
internal const val NATIVE_TYPED_KIT_KEY = "kit"
