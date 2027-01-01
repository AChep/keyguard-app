package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.fold
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingDoneActions
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingMode
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStep
import com.artemchep.keyguard.feature.auth.keyguard.pairing.PairingStepContent
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.native_grant_title
import com.artemchep.keyguard.res.native_pair_add_title
import com.artemchep.keyguard.res.native_pair_invite_title
import com.artemchep.keyguard.res.native_pair_invited_title
import com.artemchep.keyguard.res.native_pair_join_title
import com.artemchep.keyguard.res.native_pair_recover_help_title
import com.artemchep.keyguard.res.native_pair_recover_title
import com.artemchep.keyguard.ui.FlatSimpleNote
import com.artemchep.keyguard.ui.ScaffoldColumn
import com.artemchep.keyguard.ui.SimpleNote
import com.artemchep.keyguard.ui.skeleton.SkeletonText
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

@Composable
fun NativeAccountPairScreen(
    accountId: String?,
    addScreenId: String?,
    invitee: String? = null,
    invited: Boolean = false,
    helpsRecover: Boolean = false,
    kit: NativeTypedKit? = null,
    mode: PairingMode = defaultPairingMode(accountId),
    codeRelay: NativeCodeRelay? = null,
) {
    val loadableState = produceNativeAccountPairScreenState(
        accountId = accountId,
        invitee = invitee,
        invited = invited,
        helpsRecover = helpsRecover,
        kit = kit,
        mode = mode,
        codeRelay = codeRelay,
    )
    val title = when {
        accountId != null && helpsRecover -> Res.string.native_pair_recover_help_title
        accountId != null && invitee != null -> Res.string.native_pair_invite_title
        accountId != null -> Res.string.native_pair_add_title
        invited -> Res.string.native_pair_invited_title
        kit != null -> Res.string.native_pair_recover_title
        else -> Res.string.native_pair_join_title
    }
    val entry = LocalNavigationEntry.current
    val controller = LocalNavigationController.current
    val complete = remember(entry, controller, addScreenId) {
        PairCompletion {
            controller.queue(NavigationIntent.PopById(addScreenId ?: entry.id, exclusive = false))
        }
    }
    val back = complete.takeIf { accountId == null && loadableState.getOrNull()?.step is PairingStep.Done }
    if (back != null) {
        DisposableEffect(entry, back) {
            back.unregister = entry.interceptBackPress(back)
            onDispose { back.detach() }
        }
    }
    NativeAccountPairContent(
        loadableState = loadableState,
        title = stringResource(title),
        onDone = complete,
        onBack = back,
    )
}

private class PairCompletion(private val close: () -> Unit) : () -> Unit {
    var unregister: (() -> Unit)? = null
    private var sent = false

    fun detach() {
        unregister?.invoke()
        unregister = null
    }

    override fun invoke() {
        if (sent) return
        sent = true
        detach()
        close()
    }
}

/** The pairing, built from the panels of linked devices' pairing: a code, a scan, the digits, a failure. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NativeAccountPairContent(
    loadableState: Loadable<NativeAccountPairState>,
    title: String,
    onDone: () -> Unit,
    onBack: (() -> Unit)?,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    ScaffoldColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        topBar = {
            LargeToolbar(
                title = {
                    Text(
                        text = title,
                    )
                },
                navigationIcon = {
                    NavigationIcon(onBack = onBack)
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) {
        loadableState.fold(
            ifLoading = {
                SkeletonText(
                    modifier = Modifier
                        .padding(horizontal = Dimens.textHorizontalPadding)
                        .fillMaxWidth(fraction = 0.6f),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            ifOk = { state ->
                PairingHints(state)
                PairingStepContent(
                    step = state.step,
                    doneActions = {
                        PairingDoneActions(
                            onDone = onDone,
                            secondaryTitle = stringResource(Res.string.native_grant_title),
                            onSecondary = state.onGiveAccess,
                        )
                    },
                )
                if (state.pairingRequiresPremium) {
                    NativeRelayPremiumActions()
                }
            },
        )
    }
}

/** Where to go on the other device, and what it gets; each only where the [state] has it. */
@Composable
private fun PairingHints(state: NativeAccountPairState) {
    if (state.instructions != null) {
        Text(
            text = state.instructions,
            modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (state.warning != null) {
        Spacer(Modifier.height(8.dp))
        FlatSimpleNote(
            type = SimpleNote.Type.WARNING,
            text = state.warning,
        )
    }
}
