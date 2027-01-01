package com.artemchep.keyguard.feature.auth.nativeaccount

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.awaitPromptResult
import com.artemchep.keyguard.feature.navigation.DialogRouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope

/** What the person did with a recovery kit's code shown to them. */
internal enum class NativeKitCodeResult {
    /** "I have saved it": the waiting ends. */
    Saved,

    /** "Discard it": the waiting ends once the person confirms it again. */
    Discard,

    /** The dialog went with neither: the code still waits. */
    Closed,
}

/**
 * Shows the code of a recovery kit as the format writes it on [paper], with what it is for and
 * two ways out. The characters are the caller's: it wipes them once this transmits, which it
 * does exactly once, also when the dialog just goes. The route has no descriptor, so nothing
 * of it is saved with the navigation's state.
 */
internal class NativeKitCodeRoute(internal val paper: CharArray) : DialogRouteForResult<NativeKitCodeResult> {
    @Composable
    override fun Content(transmitter: RouteResultTransmitter<NativeKitCodeResult>) {
        NativeKitCodeScreen(
            paper = paper,
            transmitter = transmitter,
        )
    }

    override fun toString(): String = "NativeKitCodeRoute([redacted])"
}

/** Own the temporary characters until the dialog replies, is cancelled or cannot be opened. */
internal suspend fun RememberStateFlowScope.awaitNativeKitCode(
    factory: ConfirmationRouteFactory,
    paper: CharArray,
): NativeKitCodeResult = try {
    awaitPromptResult(factory, NativeKitCodeResult.Closed) { NativeKitCodeRoute(paper) }
} finally {
    paper.fill('\u0000')
}
