package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
import com.artemchep.keyguard.common.usecase.GetProfiles
import com.artemchep.keyguard.core.store.bitwarden.P2pNetwork
import com.artemchep.keyguard.feature.auth.keyguard.awaitKeyguardAuthorityPassword
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingController
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRead
import com.artemchep.keyguard.feature.nativeaccount.pair.CodeRefusal
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeSigningAction
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeAccountPairingLauncher
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairApproval
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeRelayTokenPrompt
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_main_add_account_title
import com.artemchep.keyguard.res.app_link_pairing_error_invalid_code
import com.artemchep.keyguard.res.app_link_pairing_method_scan_title
import com.artemchep.keyguard.res.app_link_pairing_method_show_title
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.home_settings_label
import com.artemchep.keyguard.res.linked_vault_send_pairing_code_action
import com.artemchep.keyguard.res.native_pair_access_warning
import com.artemchep.keyguard.res.native_pair_add_title
import com.artemchep.keyguard.res.native_pair_code_instructions
import com.artemchep.keyguard.res.native_pair_host_label
import com.artemchep.keyguard.res.native_pair_invite_title
import com.artemchep.keyguard.res.native_pair_invitee_label
import com.artemchep.keyguard.res.native_pair_join_code_instructions
import com.artemchep.keyguard.res.native_pair_join_title
import com.artemchep.keyguard.res.native_pair_peer_label
import com.artemchep.keyguard.res.native_pair_recover_helper_label
import com.artemchep.keyguard.res.native_pair_recover_peer_label
import com.artemchep.keyguard.res.native_pair_recover_title
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
fun produceNativeAccountPairScreenState(
    accountId: String?,
    invitee: String? = null,
    invited: Boolean = false,
    helpsRecover: Boolean = false,
    kit: NativeTypedKit? = null,
    mode: PairingMode = defaultPairingMode(accountId),
    codeRelay: NativeCodeRelay? = null,
): Loadable<NativeAccountPairState> = with(currentKoinScope()) {
    val launcher = get<NativeAccountPairingLauncher>()
    val approvals = get<NativeApprovalStoreManager>()
    val host = get<NativeHostStatements>()
    val profiles = get<GetProfiles>()
    val confirmationRouteFactory = get<ConfirmationRouteFactory>()
    val confirmAccessByPassword = get<ConfirmAccessByPasswordUseCase>()
    produceScreenState(
        initial = Loadable.Loading,
        key = "native_account_pair",
        args = arrayOf(
            accountId,
            invitee,
            invited,
            helpsRecover,
            kit,
            mode,
            codeRelay,
            launcher,
            confirmationRouteFactory,
            confirmAccessByPassword,
        ),
    ) {
        val title = pairingTitle(accountId, invitee, kit)
        val vaultName = accountId?.let { profiles.vaultName(it) }
        nativeAccountPairStateProducer(
            accountId = accountId,
            invitee = invitee,
            invited = invited,
            helpsRecover = helpsRecover,
            kit = kit,
            mode = mode,
            codeRelay = codeRelay,
            vaultName = vaultName,
            launcher = launcher,
            giveAccess = { guest ->
                accountId
                    ?.takeIf { host.sharingOptions(it, guest).bind()?.rows?.isNotEmpty() == true }
                    ?.let { id -> onClick { grantNativeAccess(id, guest, host, confirmationRouteFactory) } }
            },
            approval = accountId?.takeUnless { helpsRecover }?.let { id ->
                { action, retry ->
                    requestPairApproval(id, invitee, vaultName, approvals, confirmationRouteFactory, action, retry)
                }
            },
            relayToken = { url, reason -> requestNativeRelayToken(confirmationRouteFactory, url, reason) },
            password = {
                awaitKeyguardAuthorityPassword(
                    confirmationRouteFactory = confirmationRouteFactory,
                    confirmAccessByPassword = confirmAccessByPassword,
                    title = title,
                    icon = icon(if (kit != null) Icons.Outlined.Key else Icons.Outlined.Devices),
                )
            },
        )
    }
}

/** The name of the vault [accountId] as the app lists it; of its kind if it has none. */
private suspend fun GetProfiles.vaultName(accountId: String): String? = invoke().first()
    .firstOrNull { it.accountId == accountId }
    ?.run { name.ifBlank { accountHost } }

/**
 * Asks this device's person to sign: the [invitee] in, or a device of their own. The latter names
 * the vault that device gets access to ([vaultName]).
 */
@Suppress("LongParameterList") // What is approved, and what the dialog is asked with.
internal suspend fun RememberStateFlowScope.requestPairApproval(
    accountId: String,
    invitee: String?,
    vaultName: String?,
    manager: NativeApprovalStoreManager?,
    factory: ConfirmationRouteFactory,
    action: NativeSigningAction,
    retry: Boolean,
): NativeApproval? = requestNativeApproval(
    accountId,
    manager,
    factory,
    translate(pairingTitle(accountId, invitee, kit = null)),
    action,
    icon = icon(if (invitee != null) Icons.Outlined.PersonAdd else Icons.Outlined.Devices),
    subtitle = invitee ?: vaultName,
    message = vaultName
        ?.takeIf { invitee == null }
        ?.let { translate(Res.string.native_pair_access_warning, it) },
    passwordError = if (retry) translate(Res.string.error_incorrect_password) else null,
)

private fun pairingTitle(
    accountId: String?,
    invitee: String?,
    kit: NativeTypedKit?,
): StringResource = when {
    invitee != null -> Res.string.native_pair_invite_title
    accountId != null -> Res.string.native_pair_add_title
    kit != null -> Res.string.native_pair_recover_title
    else -> Res.string.account_main_add_account_title
}

/**
 * The screen of a pairing of a native account: with an [accountId] this device has the account
 * and adds it to another device, or with an [invitee] invites that person; without one it is
 * added to an account of its person, or, where [invited], reads an invitation. Where a device is
 * added [mode] says whether this one shows the code or reads the other one's; a device that shows
 * it before it has the account does so at the [codeRelay]. With [helpsRecover] it shows a code by
 * which someone recovers with their kit; with a [kit] it reads one, to recover with it. The
 * pairing starts at once; a new code or a retry is a new pairing. Nothing of a pairing is
 * persisted, and the [kit] and the [codeRelay] are wiped once the screen goes.
 */
// The kinds of pairing the screen starts.
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
suspend fun RememberStateFlowScope.nativeAccountPairStateProducer(
    accountId: String?,
    launcher: NativeAccountPairingLauncher,
    password: KeyguardPasswordPrompt,
    invitee: String? = null,
    invited: Boolean = false,
    helpsRecover: Boolean = false,
    kit: NativeTypedKit? = null,
    mode: PairingMode = defaultPairingMode(accountId),
    codeRelay: NativeCodeRelay? = null,
    vaultName: String? = null,
    approval: NativePairApproval? = null,
    relayToken: NativeRelayTokenPrompt? = null,
    giveAccess: suspend (Id) -> (() -> Unit)? = { null },
): Flow<Loadable<NativeAccountPairState>> {
    // After a vault lock the restored route has no kit's code, or no relay. Return to Add for a fresh one.
    if (kit?.wiped == true || (codeRelay != null && codeRelay.network == null)) {
        navigatePopSelf()
        return emptyFlow()
    }
    screenScope.coroutineContext.job.invokeOnCompletion {
        kit?.wipe()
        codeRelay?.forget()
    }
    val addsDevice = invitee == null && !invited && !helpsRecover && kit == null
    val peerLabel = when {
        accountId != null && helpsRecover -> translate(Res.string.native_pair_recover_peer_label)
        accountId != null && invitee != null -> translate(Res.string.native_pair_invitee_label)
        accountId == null && invited -> translate(Res.string.native_pair_host_label)
        accountId == null && kit != null -> translate(Res.string.native_pair_recover_helper_label)
        else -> translate(Res.string.native_pair_peer_label)
    }
    val joined = MutableStateFlow<Id?>(null)
    val pairings = PairingController(this, codeError = ::nativePairingCodeError)
    if (accountId != null && helpsRecover) {
        pairings.start(PairingMode.SHOW_CODE) { scope ->
            launcher.showRecovery(accountId, peerLabel, scope)
        }
    } else if (accountId == null && kit != null) {
        pairings.start(PairingMode.SCAN_CODE) { scope ->
            // The pairing reads the kit at once: its copy goes as soon as it returns.
            val chars = kit.copy()
            try {
                launcher.recover(chars, peerLabel, password, scope, relayToken)
            } finally {
                chars.fill('\u0000')
            }
        }
    } else if (accountId != null) {
        pairings.start(mode) { scope ->
            joined.value = null
            val prompt: NativePairApproval =
                approval ?: { _, _ -> password()?.let(NativeApproval::Password) }
            launcher.signingPairing(accountId, invitee, peerLabel, scope, prompt, relayToken) { joined.value = it }
        }
    } else {
        val purpose = if (invited) PairingPurpose.Invite else PairingPurpose.AddDevice
        pairings.start(mode) { scope ->
            val network = codeRelay?.network ?: P2pNetwork()
            launcher.read(purpose, peerLabel, password, scope, relayToken, codeNetwork = network)
        }
    }
    val instructions = if (addsDevice) pairingInstructions(hasAccount = accountId != null, mode) else null
    // The system prompt that approves the new device has no room for it.
    val warning = vaultName
        ?.takeIf { addsDevice }
        ?.let { translate(Res.string.native_pair_access_warning, it) }
    return pairings.stateFlow
        .map { pairing ->
            val step = pairing?.step
            val meeting = step is PairingStep.ShowCode || step is PairingStep.Scan
            val state = NativeAccountPairState(
                step = step,
                instructions = instructions.takeIf { meeting },
                warning = warning.takeIf { step is PairingStep.Scan },
                onGiveAccess = if (step is PairingStep.Done) joined.value?.let { giveAccess(it) } else null,
            )
            Loadable.Ok(state)
        }
}

/** Where the person goes on the other device, which takes the other side of the code. */
private suspend fun TranslatorScope.pairingInstructions(
    hasAccount: Boolean,
    mode: PairingMode,
): String {
    val settings = translate(Res.string.home_settings_label)
    val method = when (mode) {
        PairingMode.SHOW_CODE -> translate(Res.string.app_link_pairing_method_scan_title)
        PairingMode.SCAN_CODE -> translate(Res.string.app_link_pairing_method_show_title)
    }
    return if (hasAccount) {
        translate(
            Res.string.native_pair_code_instructions,
            settings,
            translate(Res.string.account_main_add_account_title),
            translate(Res.string.native_pair_join_title),
            method,
        )
    } else {
        translate(
            Res.string.native_pair_join_code_instructions,
            settings,
            translate(Res.string.linked_vault_send_pairing_code_action),
            method,
        )
    }
}

/**
 * Returns why [text] is not handed to a native account's pairing, or `null` if it reads as a code
 * of one, or as one the pairing refuses with a reason the user can act on: another scope, purpose
 * or version. Only text that is no code at all is not handed over.
 */
internal fun nativePairingCodeError(text: String): StringResource? =
    when (val read = NativePairingCode.readText(text)) {
        is CodeRead.Ok -> {
            read.code.secret.fill(0)
            null
        }

        is CodeRead.Refused ->
            Res.string.app_link_pairing_error_invalid_code
                .takeIf { read.reason == CodeRefusal.Malformed }
    }
