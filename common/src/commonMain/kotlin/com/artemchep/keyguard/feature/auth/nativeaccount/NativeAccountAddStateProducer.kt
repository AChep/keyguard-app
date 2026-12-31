package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.URL_PEER_TO_PEER_ACCOUNTS
import com.artemchep.keyguard.common.io.effectTap
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.AddNativeAccount
import com.artemchep.keyguard.common.usecase.AddNativeAccountParams
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.Validated
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.validatedTitle
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.keyguard.pairing.pairingMethodActions
import com.artemchep.keyguard.feature.auth.keyguard.translateKeyguardRelayName
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountAddRelayRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitConfirmationDialog
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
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
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope

@Composable
fun produceNativeAccountAddScreenState(type: NativeAccountToken.Type): Loadable<NativeAccountAddState> =
    with(currentKoinScope()) {
        val addNativeAccount = get<AddNativeAccount>()
        val confirmationRouteFactory = get<ConfirmationRouteFactory>()
        val confirmAccessByPassword = get<ConfirmAccessByPasswordUseCase>()
        produceScreenState(
            initial = Loadable.Loading,
            key = "native_account_add:$type",
            args = arrayOf(
                type,
                addNativeAccount,
                confirmationRouteFactory,
                confirmAccessByPassword,
            ),
        ) {
            nativeAccountAddStateProducer(
                type = type,
                addNativeAccount = addNativeAccount,
                confirmationRouteFactory = confirmationRouteFactory,
                confirmAccessByPassword = confirmAccessByPassword,
            )
        }
    }

/**
 * Makes a native account of the [type]. Only a shareable account has invites
 * and recovery kits, so only it offers to join by one.
 * Linked devices settings are copied only on request.
 */
suspend fun RememberStateFlowScope.nativeAccountAddStateProducer(
    type: NativeAccountToken.Type,
    addNativeAccount: AddNativeAccount,
    confirmationRouteFactory: ConfirmationRouteFactory,
    confirmAccessByPassword: ConfirmAccessByPasswordUseCase,
): Flow<Loadable<NativeAccountAddState>> {
    val actionExecutor = screenExecutor()

    // The person was invited to an account on another device: this one reads its code.
    fun onJoinInvited() {
        val route = NativeAccountPairRoute(accountId = null, invited = true, addScreenId = screenId)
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
        network: P2pNetwork,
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
            network = network,
        )
        val io = addNativeAccount(params)
            .effectTap {
                screenScope.launch { navigatePopSelf() }
            }
        actionExecutor.execute(io)
    }

    val selection = MutableStateFlow(P2pNetwork())
    val joinActions = joinActions { selection.value }

    fun editRelay() {
        val route = registerRouteResultReceiver(NativeAccountAddRelayRoute { selection.value }) {
            selection.value = it
        }
        navigate(NavigationIntent.NavigateToRoute(route))
    }

    val nameHandle = textFieldHandle("name")
    val nameFlow = nameHandle.sink
        .map { cell ->
            cell to validatedTitle(cell.text)
        }
    val shareable = type == NativeAccountToken.Type.Shareable
    return combine(
        nameFlow,
        selection,
        actionExecutor.isExecutingFlow,
    ) { (cell, nameValidated), network, isLoading ->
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
            relayStorage = network.relayStorage,
            relayName = translateKeyguardRelayName(network),
            onRelaySettings = ::editRelay.takeUnless { isLoading },
            isLoading = isLoading,
            onAddClick = if (name != null && !isLoading) {
                onClick {
                    onAdd(name, network)
                }
            } else {
                null
            },
            joinActions = joinActions.takeUnless { isLoading } ?: persistentListOf(),
            onJoinInvitedClick = ::onJoinInvited.takeIf { canJoinShared },
            onRecoverClick = onClick { onRecover() }.takeIf { canJoinShared },
            onGuideClick = ::onGuide,
        )
        Loadable.Ok(state)
    }
}

/**
 * Adds an account that another device of the person has: either device shows the code, this one at
 * the [relay] chosen on the screen by then.
 */
private fun RememberStateFlowScope.joinActions(relay: () -> P2pNetwork) = pairingMethodActions { scan ->
    val route = NativeAccountPairRoute(
        accountId = null,
        addScreenId = screenId,
        mode = if (scan) PairingMode.SCAN_CODE else PairingMode.SHOW_CODE,
        codeRelay = if (scan) null else NativeCodeRelay(relay()),
    )
    navigate(NavigationIntent.NavigateToRoute(route))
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
