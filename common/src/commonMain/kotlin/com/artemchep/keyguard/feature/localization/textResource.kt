package com.artemchep.keyguard.feature.localization

import kotlin.jvm.JvmName

import com.artemchep.keyguard.platform.LeContext
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString

suspend fun textResource(
    res: StringResource,
    context: LeContext,
): String = getString(res)

suspend fun textResource(
    res: StringResource,
    context: LeContext,
    vararg args: Any,
): String = getString(res, *args)

suspend fun textResource(
    res: PluralStringResource,
    context: LeContext,
    quantity: Int,
    vararg args: Any,
): String = getPluralString(res, quantity, *args)

suspend fun textResource(
    text: TextHolder,
    context: LeContext,
): String = text.resolveText()

internal suspend fun TextHolder.resolveText(): String = when (this) {
    is TextHolder.Value -> data
    is TextHolder.Res -> getString(data)
    is TextHolder.Formatted -> getString(format, argument.resolveText())
}

@JvmName("textResourceNullable")
suspend fun textResource(
    text: TextHolder?,
    context: LeContext,
): String? = text?.let {
    textResource(
        text = it,
        context = context,
    )
}
