package com.artemchep.keyguard.desktop.tray

import androidx.compose.material.icons.Icons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import com.artemchep.keyguard.platform.CurrentPlatform
import com.artemchep.keyguard.platform.Platform
import com.artemchep.keyguard.ui.icons.KeyguardLogo
import org.jetbrains.skia.Image

private const val WINDOWS_TRAY_ICON = "/tray-windows.png"

/** About 16 pt, the weight of the system's own menu bar items. */
private const val MACOS_GLYPH_SCALE = 1.05f

/** Breeze draws its 22 px status icons 16 px tall. */
private const val KDE_GLYPH_SCALE = 0.85f

/**
 * The tray draws the glyph into a square: an 18 pt one in the macOS menu bar, the
 * panel's icon size on Linux. The glyph spans 20.5 of its 24 units.
 */
internal fun trayGlyphScale(
    platform: Platform = CurrentPlatform,
    desktop: String? = System.getenv("XDG_CURRENT_DESKTOP"),
): Float = when {
    platform is Platform.Desktop.MacOS -> MACOS_GLYPH_SCALE
    platform is Platform.Desktop.Linux && desktop.isKde() -> KDE_GLYPH_SCALE
    else -> 1f
}

private fun String?.isKde() = orEmpty()
    .split(':')
    .any { it.equals("KDE", ignoreCase = true) }

/** The monochrome glyph for the macOS menu bar and Linux trays. */
@Composable
internal fun rememberTrayGlyph(): ImageVector = remember {
    Icons.Outlined.KeyguardLogo.scaled(trayGlyphScale())
}

/** The app icon cropped to fill the notification area's square, as Windows tray icons do. */
@Composable
internal fun rememberWindowsTrayIcon(): Painter = remember {
    val bytes = object {}.javaClass.getResourceAsStream(WINDOWS_TRAY_ICON)
        .let(::requireNotNull)
        .use { it.readAllBytes() }
    val bitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()
    BitmapPainter(bitmap)
}

/** A copy of the vector, scaled around its center within the same viewport. */
internal fun ImageVector.scaled(scale: Float): ImageVector {
    if (scale == 1f) return this
    return ImageVector.Builder(
        name = name,
        defaultWidth = defaultWidth,
        defaultHeight = defaultHeight,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        tintColor = tintColor,
        tintBlendMode = tintBlendMode,
        autoMirror = autoMirror,
    )
        .addGroup(
            scaleX = scale,
            scaleY = scale,
            pivotX = viewportWidth / 2f,
            pivotY = viewportHeight / 2f,
        )
        .apply { root.forEach(::addNode) }
        .clearGroup()
        .build()
}

private fun ImageVector.Builder.addNode(node: VectorNode) {
    when (node) {
        is VectorPath -> addPath(
            pathData = node.pathData,
            pathFillType = node.pathFillType,
            name = node.name,
            fill = node.fill,
            fillAlpha = node.fillAlpha,
            stroke = node.stroke,
            strokeAlpha = node.strokeAlpha,
            strokeLineWidth = node.strokeLineWidth,
            strokeLineCap = node.strokeLineCap,
            strokeLineJoin = node.strokeLineJoin,
            strokeLineMiter = node.strokeLineMiter,
            trimPathStart = node.trimPathStart,
            trimPathEnd = node.trimPathEnd,
            trimPathOffset = node.trimPathOffset,
        )

        is VectorGroup -> {
            addGroup(
                name = node.name,
                rotate = node.rotation,
                pivotX = node.pivotX,
                pivotY = node.pivotY,
                scaleX = node.scaleX,
                scaleY = node.scaleY,
                translationX = node.translationX,
                translationY = node.translationY,
                clipPathData = node.clipPathData,
            )
            node.forEach(::addNode)
            clearGroup()
        }
    }
}
