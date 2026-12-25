package com.artemchep.keyguard.feature.localization

import kotlin.jvm.JvmName

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource

@Composable
fun textResource(text: TextHolder): String = when (text) {
    is TextHolder.Value -> text.data
    is TextHolder.Res -> stringResource(text.data)
    is TextHolder.Formatted -> stringResource(text.format, textResource(text.argument))
}

@JvmName("textResourceOrNull")
@Composable
fun textResource(text: TextHolder?) = when (text) {
    null -> null
    else -> textResource(text)
}
