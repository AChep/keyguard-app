package com.artemchep.keyguard.feature.sync

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.IntRect
import com.artemchep.keyguard.feature.navigation.DialogRoute

/**
 * The sync status popup: a bottom sheet on compact windows, or a popover
 * next to the control that opened it on wide windows.
 */
data class SyncStatusRoute(
    val args: Args = Args(),
) : DialogRoute {
    data class Args(
        val presentation: Presentation = Presentation.SHEET,
        /**
         * The bounds of the control that opened the popup, in window
         * coordinates. The popover is placed next to it.
         */
        val anchor: IntRect? = null,
    )

    enum class Presentation {
        SHEET,
        POPOVER,
    }

    @Composable
    override fun Content() {
        SyncStatusScreen(
            args = args,
        )
    }
}
