package com.artemchep.keyguard.feature.home.settings.shortcuts

import androidx.compose.ui.input.key.Key
import com.artemchep.keyguard.common.model.GlobalShortcutBinding
import com.artemchep.keyguard.feature.navigation.keyboard.toGlobalShortcutKey
import com.artemchep.keyguard.platform.Platform

private val modifierKeys =
    setOf(
        Key.CtrlLeft,
        Key.CtrlRight,
        Key.ShiftLeft,
        Key.ShiftRight,
        Key.AltLeft,
        Key.AltRight,
        Key.MetaLeft,
        Key.MetaRight,
    )

/** Turns a key press in the recorder into a draft binding. */
internal class ShortcutRecorder(
    private val platform: Platform,
) {
    sealed interface Result {
        data object Ignored : Result

        data object Cancel : Result

        data object Traverse : Result

        data object Invalid : Result

        data class Captured(
            val binding: GlobalShortcutBinding,
        ) : Result
    }

    @Suppress("LongParameterList")
    fun handle(
        key: Key,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean,
        meta: Boolean,
        altGraph: Boolean,
    ): Result {
        val command = ctrl || alt || meta
        return when {
            key in modifierKeys -> {
                Result.Ignored
            }

            key == Key.Escape && !command && !shift -> {
                Result.Cancel
            }

            key == Key.Tab && !command -> {
                Result.Traverse
            }

            altGraph -> {
                Result.Invalid
            }

            else -> {
                val shortcutKey = key.toGlobalShortcutKey() ?: return Result.Invalid
                val binding = GlobalShortcutBinding(shortcutKey, ctrl, shift, alt, meta)
                if (binding.isValid(platform)) Result.Captured(binding) else Result.Invalid
            }
        }
    }
}
