package com.artemchep.keyguard.feature.localization

import kotlin.jvm.JvmInline

import org.jetbrains.compose.resources.StringResource

sealed interface TextHolder {
    @JvmInline
    value class Value(
        val data: String,
    ) : TextHolder

    @JvmInline
    value class Res(
        val data: StringResource,
    ) : TextHolder

    /** Resolve the argument in the same locale as the surrounding message. */
    data class Formatted(
        val format: StringResource,
        val argument: TextHolder,
    ) : TextHolder
}

@Suppress("NOTHING_TO_INLINE")
inline fun StringResource.wrap() = TextHolder.Res(this)
