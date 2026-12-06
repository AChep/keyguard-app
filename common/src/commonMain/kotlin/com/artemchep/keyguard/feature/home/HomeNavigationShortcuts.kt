package com.artemchep.keyguard.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.common.model.GlobalShortcutKey
import com.artemchep.keyguard.common.service.keyboard.KeyboardShortcutsServiceHost
import com.artemchep.keyguard.feature.home.navigation.HomeNavigationItem
import com.artemchep.keyguard.feature.home.settings.shortcuts.displayText
import com.artemchep.keyguard.feature.navigation.DialogRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationEntry
import com.artemchep.keyguard.feature.navigation.keyboard.KeyPress
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import com.artemchep.keyguard.feature.navigation.keyboard.LocalShortcutHintsVisible
import com.artemchep.keyguard.feature.navigation.keyboard.toKeyShortcut
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.LocalWindowId
import com.artemchep.keyguard.platform.Platform
import kotlinx.collections.immutable.ImmutableList
import org.koin.compose.koinInject

private val homeNavigationShortcuts = listOf(
    GlobalShortcutKey.Digit1,
    GlobalShortcutKey.Digit2,
    GlobalShortcutKey.Digit3,
    GlobalShortcutKey.Digit4,
    GlobalShortcutKey.Digit5,
    GlobalShortcutKey.Digit6,
    GlobalShortcutKey.Digit7,
    GlobalShortcutKey.Digit8,
    GlobalShortcutKey.Digit9,
).map { key ->
    KeyShortcut(
        key = key,
        isCtrlPressed = true,
    )
}

/**
 * The shortcut that opens the home navigation item at the [index]: Ctrl,
 * or Cmd on macOS, and the number of the item. Items after the ninth
 * have none.
 */
internal fun homeNavigationShortcut(index: Int): KeyShortcut? = homeNavigationShortcuts.getOrNull(index)

/** The index of the home navigation item this key press opens on the [platform]. */
internal fun KeyPress.toHomeNavigationIndex(
    platform: Platform = CurrentPlatform,
): Int? = homeNavigationShortcuts
    .indexOf(toKeyShortcut(platform))
    .takeIf { it >= 0 }

/**
 * Opens the item of the [routes] with the number of the [homeNavigationShortcut],
 * like a click on it. Items in the overflow menu count too.
 */
@Composable
internal fun HomeNavigationShortcutsEffect(
    backStack: ImmutableList<NavigationEntry>,
    routes: ImmutableList<HomeNavigationItem>,
) {
    val keyboardShortcutsService = koinInject<KeyboardShortcutsServiceHost>()
    val windowId = LocalWindowId.current
    val updatedController by rememberUpdatedState(LocalNavigationController.current)
    val updatedBackStack by rememberUpdatedState(backStack)
    val updatedRoutes by rememberUpdatedState(routes)
    // The entry that hosts the home router is in no router's stack, so
    // no router would ask its interceptors. Registers like a router.
    DisposableEffect(keyboardShortcutsService, windowId) {
        val unregister = keyboardShortcutsService.register(windowId) { keyPress ->
            val item = keyPress.toHomeNavigationIndex()
                ?.let(updatedRoutes::getOrNull)
                ?: return@register false
            // A dialog takes the clicks on the navigation, so it takes the keys too.
            if (updatedBackStack.topShowsDialog()) {
                return@register false
            }
            navigateOnClick(updatedController, item)
            true
        }
        onDispose {
            unregister()
        }
    }
}

/**
 * The hint of an item of the [routes], the key of its shortcut, like "1".
 * `null` while the hints of the shortcuts are hidden, a dialog blocks the
 * shortcuts, see [HomeNavigationShortcutsEffect], or the item has none.
 * Only the navigation bar asks, so the shortcuts work whenever it does.
 */
@Composable
internal fun rememberHomeNavigationShortcutHint(
    backStack: ImmutableList<NavigationEntry>,
    routes: ImmutableList<HomeNavigationItem>,
): (HomeNavigationItem) -> String? {
    val hintsVisibleState = LocalShortcutHintsVisible.current
    val updatedBackStack by rememberUpdatedState(backStack)
    val visibleState = remember(hintsVisibleState) {
        derivedStateOf {
            hintsVisibleState.value && !updatedBackStack.topShowsDialog()
        }
    }
    return remember(routes, visibleState) {
        { item ->
            if (visibleState.value) {
                homeNavigationShortcut(routes.indexOf(item))?.key?.displayText()
            } else {
                null
            }
        }
    }
}

private fun List<NavigationEntry>.topShowsDialog(): Boolean = lastOrNull()?.showsDialog() == true

/**
 * `true` if the entry is a dialog, or the top of a router inside it shows
 * one. Dialogs opened from a tab with its own router, like the vault, stay
 * in that router and never reach the home stack.
 */
private fun NavigationEntry.showsDialog(): Boolean = route is DialogRoute ||
    subStacks.values.any { pile ->
        pile.value.lastOrNull()?.value?.lastOrNull()?.showsDialog() == true
    }
