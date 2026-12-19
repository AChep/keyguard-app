package com.artemchep.keyguard.feature.entryicon

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.navigation.DialogRouteForResult
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter

internal sealed interface EntryIconResult {
    data object ChooseImage : EntryIconResult
    data class Image(val image: EntryImage) : EntryIconResult
    data class Predefined(val icon: KeePassIcon) : EntryIconResult
}

internal data class EntryIconPickerRoute(
    val selected: KeePassIcon,
    val image: EntryImage?,
    val images: List<EntryImage>,
) : DialogRouteForResult<EntryIconResult> {
    @Composable
    override fun Content(transmitter: RouteResultTransmitter<EntryIconResult>) {
        EntryIconPickerScreen(this, transmitter)
    }
}
