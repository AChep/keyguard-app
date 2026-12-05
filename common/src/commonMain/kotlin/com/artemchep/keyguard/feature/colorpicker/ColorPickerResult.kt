package com.artemchep.keyguard.feature.colorpicker

import com.artemchep.keyguard.common.model.ArgbColor

sealed interface ColorPickerResult {
    data object Deny : ColorPickerResult

    data class Confirm(
        val color: ArgbColor,
    ) : ColorPickerResult
}
