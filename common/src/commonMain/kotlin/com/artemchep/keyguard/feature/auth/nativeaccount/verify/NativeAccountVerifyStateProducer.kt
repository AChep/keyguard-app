package com.artemchep.keyguard.feature.auth.nativeaccount.verify

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.largetype.LargeTypeRoute
import com.artemchep.keyguard.feature.localization.wrap
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprint
import com.artemchep.keyguard.provider.nativeaccount.people.NativeVaultFingerprints
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.copy
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koin.compose.currentKoinScope

@Composable
internal fun produceNativeAccountVerifyScreenState(accountId: String): Loadable<NativeAccountVerifyState> =
    with(currentKoinScope()) {
        produceNativeAccountVerifyScreenState(
            accountId = accountId,
            fingerprints = get(),
        )
    }

@Composable
internal fun produceNativeAccountVerifyScreenState(
    accountId: String,
    fingerprints: NativeVaultFingerprints,
): Loadable<NativeAccountVerifyState> = produceScreenState(
    initial = Loadable.Loading,
    key = "native_account_verify:$accountId",
    args = arrayOf(
        accountId,
        fingerprints,
    ),
) {
    nativeAccountVerifyStateProducer(
        fingerprintFlow = fingerprints.fingerprint(accountId),
    )
}

/**
 * Show the digits from [fingerprintFlow] with copy and large type actions.
 * The screen stays in the loading state until the owner's keys are available.
 */
internal fun RememberStateFlowScope.nativeAccountVerifyStateProducer(
    fingerprintFlow: Flow<NativeVaultFingerprint?>,
): Flow<Loadable<NativeAccountVerifyState>> {
    val copyText = copier()
    return fingerprintFlow
        .map { fingerprint ->
            fingerprint
                ?: return@map Loadable.Loading
            val digits = fingerprint.groups.joinToString(separator = " ")
            val actions = listOfNotNull(
                copyText.FlatItemAction(
                    id = "native.fingerprint.copy",
                    title = Res.string.copy.wrap(),
                    value = digits,
                    type = CopyText.Type.FINGERPRINT,
                ),
                // A group a phrase, as a card's number.
                LargeTypeRoute.showInLargeTypeActionOrNull(
                    translator = this,
                    text = digits,
                    split = true,
                    navigate = ::navigate,
                ),
                LargeTypeRoute.showInLargeTypeActionAndLockOrNull(
                    translator = this,
                    text = digits,
                    split = true,
                    navigate = ::navigate,
                ),
            )
            val state = NativeAccountVerifyState(
                groups = fingerprint.groups.toPersistentList(),
                actions = actions.toPersistentList(),
            )
            Loadable.Ok(state)
        }
}
