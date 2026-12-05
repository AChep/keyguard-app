package com.artemchep.keyguard.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.artemchep.keyguard.common.model.ArgbColor

fun Color.combineAlpha(alpha: Float) = copy(alpha = this.alpha * alpha)

fun ArgbColor.toColor() = Color(argb)

fun Color.toArgbColor() = ArgbColor(toArgb())
