package com.artemchep.keyguard.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.NavItemRef
import com.artemchep.keyguard.common.model.NavItemSpec
import com.artemchep.keyguard.feature.home.navigation.HomeNavigationItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.DialogRoute
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationComposeHarness
import com.artemchep.keyguard.feature.navigation.NavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.click
import com.artemchep.keyguard.feature.navigation.press
import com.artemchep.keyguard.feature.navigation.withNavigationHarness
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.ui.mergedNodes
import com.artemchep.keyguard.ui.nodeWithText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.collections.immutable.persistentListOf

/**
 * Ctrl, or Cmd on macOS, and a digit open the home navigation item with
 * that number. While the hints of the shortcuts are visible, the items
 * show their numbers.
 */
class HomeNavigationShortcutsSceneTest {
    @Test
    fun theSecondDigitOpensTheSecondItem() = withShortcutHome {
        assertTrue(hasText(tabText(1)), "The first item is not open")
        pressShortcut(Key.Two)
        assertTrue(hasText(tabText(2)), "The second item did not open")
        assertFalse(hasText(tabText(1)))
    }

    @Test
    fun aFocusedTextFieldDoesNotTakeTheShortcut() = withShortcutHome { probe ->
        val field = scene.mergedNodes()
            .first { it.config.getOrNull(SemanticsProperties.EditableText)?.text == FIELD_TEXT }
        click(field.boundsInRoot.center)
        assertEquals(FIELD_TEXT, focusedEditableText())

        // The item of the field: nothing changes, and the digit is not typed.
        pressShortcut(Key.One)
        assertEquals(FIELD_TEXT, focusedEditableText())
        assertEquals(0, probe.fieldEdits)

        pressShortcut(Key.Two)
        assertTrue(hasText(tabText(2)), "The second item did not open")
    }

    @Test
    fun aDialogOnTheHomeStackBlocksTheShortcuts() = withShortcutHome { probe ->
        assertNotNull(probe.homeController).queue(NavigationIntent.NavigateToRoute(TestDialogRoute))
        frame()
        assertTrue(hasText(DIALOG_TEXT), "The dialog did not open")

        pressShortcut(Key.Two)
        assertFalse(hasText(tabText(2)), "The second item opened under the dialog")
        assertTrue(hasText(DIALOG_TEXT))
    }

    @Test
    fun aDialogOfTheRouterOfAnItemBlocksTheShortcuts() = withShortcutHome {
        pressShortcut(Key.Three)
        assertTrue(hasText(tabText(3)), "The third item did not open")
        router(NESTED_ROUTER).controller.queue(NavigationIntent.NavigateToRoute(TestDialogRoute))
        frame()
        assertTrue(hasText(DIALOG_TEXT), "The dialog did not open")

        pressShortcut(Key.One)
        assertFalse(hasText(tabText(1)), "The first item opened under the dialog")
        assertTrue(hasText(DIALOG_TEXT))
    }

    @Test
    fun anItemInTheOverflowMenuOpensByItsNumber() = withShortcutHome(height = OVERFLOW_HEIGHT) {
        // Only the first item fits in the rail.
        assertTrue(hasText(tabLabel(1)), "The first item is not in the rail")
        assertFalse(hasText(tabLabel(3)), "The third item is not in the overflow menu")

        pressShortcut(Key.Three)
        assertTrue(hasText(tabText(3)), "The third item did not open")
    }

    @Test
    fun aDigitPastTheLastItemDoesNothing() = withShortcutHome {
        pressShortcut(Key.Four)
        pressShortcut(Key.Nine)
        assertTrue(hasText(tabText(1)), "The first item is not open")
    }

    @Test
    fun aShortcutClosesTheOverflowMenu() = withShortcutHome(height = OVERFLOW_HEIGHT) {
        click(scene.nodeWithText(OPTIONS_LABEL).boundsInRoot.center)
        assertTrue(hasText(tabLabel(2)), "The overflow menu did not open")

        pressShortcut(Key.Three)
        assertTrue(hasText(tabText(3)), "The third item did not open")
        assertFalse(hasText(tabLabel(2)), "The overflow menu stayed open")
    }

    @Test
    fun theItemsShowTheirNumbersWhileTheHintsAreVisible() {
        val hintsVisible = mutableStateOf(false)
        withShortcutHome(hintsVisible = hintsVisible) {
            assertNoNumbers()

            hintsVisible.value = true
            frame()
            for (number in 1..ITEMS) {
                assertTrue(hasText("$number"), "Item $number shows no number")
            }

            hintsVisible.value = false
            frame()
            assertNoNumbers()
        }
    }

    @Test
    fun theItemsShowNoNumbersByDefault() = withShortcutHome {
        assertNoNumbers()
    }

    @Test
    fun aDialogHidesTheNumbers() = withShortcutHome(hintsVisible = mutableStateOf(true)) { probe ->
        assertTrue(hasText("1"), "The first item shows no number")

        assertNotNull(probe.homeController).queue(NavigationIntent.NavigateToRoute(TestDialogRoute))
        frame()
        assertTrue(hasText(DIALOG_TEXT), "The dialog did not open")
        assertNoNumbers()
    }

    @Test
    fun theOverflowMenuShowsTheNumbersOfItsItems() = withShortcutHome(
        height = OVERFLOW_HEIGHT,
        hintsVisible = mutableStateOf(true),
    ) {
        assertTrue(hasText("1"), "The first item shows no number")
        assertFalse(hasText("2"), "The overflow item shows a number")

        click(scene.nodeWithText(OPTIONS_LABEL).boundsInRoot.center)
        assertTrue(hasText(tabLabel(3)), "The overflow menu did not open")
        assertTrue(hasText("2"), "The second item shows no number")
        assertTrue(hasText("3"), "The third item shows no number")
    }
}

private fun NavigationComposeHarness.assertNoNumbers() {
    for (number in 1..ITEMS) {
        assertFalse(hasText("$number"), "Item $number shows its number")
    }
}

private const val FIELD_TEXT = "Field"
private const val DIALOG_TEXT = "Dialog"
private const val NESTED_ROUTER = "nested"

/** The English text of `options`, the label of the overflow item. */
private const val OPTIONS_LABEL = "Options"

/** The items of [withShortcutHome]. */
private const val ITEMS = 3

/** A collapsed rail fits one item and the overflow menu in this height. */
private const val OVERFLOW_HEIGHT = 250

private fun tabLabel(number: Int) = "Item $number"

private fun tabText(number: Int) = "Content $number"

/** What the items of [withShortcutHome] share with the test. */
private class ShortcutHomeProbe {
    /** The controller of the home router. */
    var homeController: NavigationController? = null

    /** The edits of the text field of the first item. */
    var fieldEdits = 0
}

/**
 * The home screen with three items: a text field, a text, and a router
 * with the id [NESTED_ROUTER]. It shows the hints of the shortcuts while
 * [hintsVisible].
 */
private fun withShortcutHome(
    height: Int = NavigationComposeHarness.WIDE_HEIGHT,
    hintsVisible: State<Boolean>? = null,
    block: NavigationComposeHarness.(ShortcutHomeProbe) -> Unit,
) = withNavigationHarness(
    modules = listOf(homeTestModule()),
) {
    val probe = ShortcutHomeProbe()
    val items = persistentListOf(
        shortcutHomeItem(1, FieldTabRoute(probe)),
        shortcutHomeItem(2, TextTabRoute),
        shortcutHomeItem(3, routerHost(NESTED_ROUTER, initial = NestedTabRoute)),
    )
    start(HomeHostRoute(items, hintsVisible), NavigationComposeHarness.WIDE_WIDTH, height)
    block(probe)
}

private fun shortcutHomeItem(number: Int, route: Route) = HomeNavigationItem(
    key = "item$number",
    spec = NavItemSpec(NavItemRef.BuiltIn("item$number")),
    testTag = null,
    route = route,
    stackId = "item$number",
    icon = Icons.Outlined.Home,
    iconSelected = Icons.Filled.Home,
    label = TextHolder.Value(tabLabel(number)),
)

/** Presses the [key] with Cmd on macOS and Ctrl elsewhere, like a user of the host would. */
private fun NavigationComposeHarness.pressShortcut(key: Key) {
    val mac = CurrentPlatform is Platform.Desktop.MacOS
    press(key, ctrl = !mac, meta = mac)
}

/** A text field that counts its edits. Shares the controller of the home router. */
private class FieldTabRoute(
    private val probe: ShortcutHomeProbe,
) : Route {
    @Composable
    override fun Content() {
        val controller = LocalNavigationController.current
        SideEffect {
            probe.homeController = controller
        }
        var text by remember { mutableStateOf(FIELD_TEXT) }
        Column {
            Text(tabText(1))
            BasicTextField(
                modifier = Modifier
                    .width(200.dp),
                value = text,
                onValueChange = {
                    text = it
                    probe.fieldEdits++
                },
            )
        }
    }
}

private object TextTabRoute : Route {
    @Composable
    override fun Content() {
        Text(tabText(2))
    }
}

private object NestedTabRoute : Route {
    @Composable
    override fun Content() {
        Text(tabText(3))
    }
}

private object TestDialogRoute : DialogRoute {
    @Composable
    override fun Content() {
        Text(DIALOG_TEXT)
    }
}
