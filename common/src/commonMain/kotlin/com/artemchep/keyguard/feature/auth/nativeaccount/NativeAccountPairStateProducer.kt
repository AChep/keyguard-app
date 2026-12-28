package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.ConfirmAccessByPasswordUseCase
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
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.keyguard.KeyguardPasswordPrompt
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostStatements
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApproval
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeApprovalStoreManager
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeAccountPairingLauncher
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairApproval
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativeRelayTokenPrompt
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.account_main_add_account_title
import com.artemchep.keyguard.res.app_link_pairing_error_invalid_code
import com.artemchep.keyguard.res.error_incorrect_password
import com.artemchep.keyguard.res.native_pair_add_title
import com.artemchep.keyguard.res.native_pair_host_label
import com.artemchep.keyguard.res.native_pair_invite_title
import com.artemchep.keyguard.res.native_pair_invitee_label
import com.artemchep.keyguard.res.native_pair_peer_label
import com.artemchep.keyguard.res.native_pair_recover_helper_label
import com.artemchep.keyguard.res.native_pair_recover_peer_label
import com.artemchep.keyguard.res.native_pair_recover_title
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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
): Loadable<NativeAccountPairState> = with(currentKoinScope()) {
    val launcher = get<NativeAccountPairingLauncher>()
    val approvals = get<NativeApprovalStoreManager>()
    val host = get<NativeHostStatements>()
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
            launcher,
            confirmationRouteFactory,
            confirmAccessByPassword,
        ),
    ) {
        val title = pairingTitle(accountId, invitee, kit)
        nativeAccountPairStateProducer(
            accountId = accountId,
            invitee = invitee,
            invited = invited,
            helpsRecover = helpsRecover,
            kit = kit,
            launcher = launcher,
            giveAccess = { guest ->
                accountId
                    ?.takeIf { host.sharingOptions(it, guest).bind()?.rows?.isNotEmpty() == true }
                    ?.let { id -> onClick { grantNativeAccess(id, guest, host, confirmationRouteFactory) } }
            },
            approval = accountId?.takeUnless { helpsRecover }?.let { id ->
                { action, retry ->
                    requestNativeApproval(
                        id,
                        approvals,
                        confirmationRouteFactory,
                        translate(title),
                        icon = icon(if (invitee != null) Icons.Outlined.PersonAdd else Icons.Outlined.Devices),
                        subtitle = invitee,
                        action = action,
                        passwordError = if (retry) translate(Res.string.error_incorrect_password) else null,
                    )
                }
            },
            relayToken = { url, retry -> requestNativeRelayToken(confirmationRouteFactory, url, retry = retry) },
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
 * and shows a code, which adds it to another device, or with an [invitee] invites that person;
 * without one it reads a code of the purpose the person chose: an account of theirs, or, where
 * [invited], an invitation. With [helpsRecover] it shows a code by which someone recovers with
 * their kit; with a [kit] it reads one, to recover with it. The pairing starts at once; a new
 * code or a retry is a new pairing. Nothing of a pairing is persisted, and the [kit] is wiped
 * once the screen goes.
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
    approval: NativePairApproval? = null,
    relayToken: NativeRelayTokenPrompt? = null,
    giveAccess: suspend (Id) -> (() -> Unit)? = { null },
): Flow<Loadable<NativeAccountPairState>> {
    // After a vault lock the restored route has no code. Return to Add for a fresh one.
    if (kit?.wiped == true) {
        navigatePopSelf()
        return emptyFlow()
    }
    kit?.let { typed -> screenScope.coroutineContext.job.invokeOnCompletion { typed.wipe() } }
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
        pairings.start(PairingMode.SHOW_CODE) { scope ->
            joined.value = null
            val prompt: NativePairApproval =
                approval ?: { _, _ -> password()?.let(NativeApproval::Password) }
            launcher.signingPairing(accountId, invitee, peerLabel, scope, prompt) { joined.value = it }
        }
    } else {
        val purpose = if (invited) PairingPurpose.Invite else PairingPurpose.AddDevice
        pairings.start(PairingMode.SCAN_CODE) { scope ->
            launcher.read(purpose, peerLabel, password, scope, relayToken)
        }
    }
    return pairings.stateFlow
        .map { pairing ->
            val state = NativeAccountPairState(
                step = pairing?.step,
                onGiveAccess = if (pairing?.step is PairingStep.Done) joined.value?.let { giveAccess(it) } else null,
            )
            Loadable.Ok(state)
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
