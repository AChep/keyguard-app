package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.navigation.RouteResultHandler
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job

@Composable
internal fun produceNativeKitCodeState(transmitter: RouteResultTransmitter<NativeKitCodeResult>): NativeKitCodeState =
    produceScreenState(
        key = "native_kit_code",
        initial = NativeKitCodeState(),
    ) {
        nativeKitCodeStateProducer(transmitter)
    }

/**
 * The ways out of a shown recovery code: each transmits once and closes the dialog; a dialog that
 * goes otherwise transmits [NativeKitCodeResult.Closed]. Nothing of it is persisted: the code is
 * not in its state at all.
 */
internal fun RememberStateFlowScope.nativeKitCodeStateProducer(
    transmitter: RouteResultTransmitter<NativeKitCodeResult>,
): Flow<NativeKitCodeState> {
    val resultHandler = RouteResultHandler(transmitter)
    screenScope.coroutineContext.job.invokeOnCompletion {
        resultHandler.complete(NativeKitCodeResult.Closed)
    }

    fun complete(result: NativeKitCodeResult) {
        resultHandler.complete(result) {
            navigatePopSelf()
        }
    }
    val copyText = copier()
    val state = NativeKitCodeState(
        onCopy = { code -> copyText.copy(code, hidden = true) },
        onSaved = { complete(NativeKitCodeResult.Saved) },
        onDiscard = { complete(NativeKitCodeResult.Discard) },
    )
    return flowOf(state)
}
