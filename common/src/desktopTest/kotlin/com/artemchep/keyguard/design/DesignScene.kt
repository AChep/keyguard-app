@file:OptIn(ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.use
import com.artemchep.keyguard.feature.navigation.LocalNavigationEntry
import com.artemchep.keyguard.feature.navigation.LocalNavigationHost
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeVisualStack
import com.artemchep.keyguard.feature.navigation.NavigationEntryImpl
import com.artemchep.keyguard.feature.navigation.NavigationHost
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.ui.LocalComposeWindow
import com.artemchep.keyguard.ui.sceneWindow
import com.artemchep.keyguard.ui.wizard.WizardPreview
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.skia.Image

internal const val DESIGN_DENSITY = 2f
internal const val DESIGN_HEIGHT = 800

private const val FRAME_NANOS = 500_000_000L
private const val FRAME_COUNT = 5

/** A window size and the settings that a design is drawn with. */
internal enum class DesignVariant(
    val id: String,
    val width: Int,
    val dark: Boolean = false,
    val fontScale: Float = 1f,
    val rtl: Boolean = false,
) {
    Phone("phone", width = 360),
    PhoneDark("phone-dark", width = 360, dark = true),
    PhoneLargeText("phone-font2", width = 360, fontScale = 2f),
    PhoneRtl("phone-rtl", width = 360, rtl = true),
    Tablet("tablet", width = 600),
    TabletWide("tablet-wide", width = 840),
    Desktop("desktop", width = 1280),
}

/**
 * Draws a settled frame of the [content] and passes it to [block], with the roots of the
 * unmerged semantics trees. Call it on the Swing event thread.
 */
internal fun <T> renderDesign(
    variant: DesignVariant,
    height: Int = DESIGN_HEIGHT,
    content: @Composable () -> Unit,
    block: (Image, List<SemanticsNode>) -> T,
): T = ImageComposeScene(
    width = (variant.width * DESIGN_DENSITY).toInt(),
    height = (height * DESIGN_DENSITY).toInt(),
    density = Density(DESIGN_DENSITY, variant.fontScale),
    layoutDirection = if (variant.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
) {
    DesignHost(dark = variant.dark, content = content)
}.use { scene ->
    // An enter animation can start another one, so give them a few frames.
    repeat(FRAME_COUNT) { frame ->
        scene.render(frame * FRAME_NANOS).close()
    }
    scene.render(FRAME_COUNT * FRAME_NANOS).use { image ->
        block(image, scene.semanticsOwners.map { it.unmergedRootSemanticsNode })
    }
}

/** The theme of the previews, and the navigation and the window that a screen expects around it. */
@Composable
private fun DesignHost(
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    WizardPreview(dark = dark) {
        val scope = rememberCoroutineScope()
        val entry = remember(scope) {
            NavigationEntryImpl(
                source = "design",
                parent = scope,
                id = "design",
                route = DesignRoute,
            )
        }
        CompositionLocalProvider(
            LocalNavigationHost provides remember { NavigationHost() },
            LocalNavigationEntry provides entry,
            // With a screen below this one the toolbar shows its back button.
            LocalNavigationNodeVisualStack provides persistentListOf(entry, entry),
            LocalComposeWindow provides sceneWindow,
        ) {
            Box(Modifier.fillMaxSize()) {
                content()
            }
        }
    }
}

private object DesignRoute : Route {
    @Composable
    override fun Content() = Unit
}
