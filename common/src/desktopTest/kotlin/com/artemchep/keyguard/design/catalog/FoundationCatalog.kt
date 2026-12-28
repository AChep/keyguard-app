package com.artemchep.keyguard.design.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.grid.ItemGrid
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.badgeContainer
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.info
import com.artemchep.keyguard.ui.theme.infoContainer
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.okContainer
import com.artemchep.keyguard.ui.theme.onInfoContainer
import com.artemchep.keyguard.ui.theme.onOkContainer
import com.artemchep.keyguard.ui.theme.onSelectedContainer
import com.artemchep.keyguard.ui.theme.onWarningContainer
import com.artemchep.keyguard.ui.theme.selectedContainer
import com.artemchep.keyguard.ui.theme.warning
import com.artemchep.keyguard.ui.theme.warningContainer

private const val GROUP = "foundations"

internal val foundationEntries = listOf(
    CatalogEntry("type-scale", GROUP, "Pick a text style by its role.") { TypeScaleSample() },
    CatalogEntry("color-roles", GROUP, "Pick a color by its meaning.") { ColorRolesSample() },
    CatalogEntry("spacing", GROUP, "Pick a gutter from Dimens and a corner from the theme.") { SpacingSample() },
)

@Composable
private fun TypeScaleSample() = CatalogPage {
    val type = MaterialTheme.typography
    TypeRole("headlineMedium", type.headlineMedium, "Title of a wizard step")
    TypeRole("headlineSmall", type.headlineSmall, "Hero title: a share, a finished pairing")
    TypeRole("titleLarge", type.titleLarge, "Toolbar and StatusCard title, dialog title on a phone")
    TypeRole("titleMedium", type.titleMedium, "Card title, vault item name")
    TypeRole("titleSmall", type.titleSmall, "Title inside a note, dialog subtitle")
    TypeRole("bodyLarge", type.bodyLarge, "Row title, value of a field")
    TypeRole("bodyMedium", type.bodyMedium, "Row text, paragraph, dialog text")
    TypeRole("bodySmall", type.bodySmall, "Note text, footnote")
    TypeRole("labelLarge", type.labelLarge, "Button, section header, empty view")
    TypeRole("labelMedium", type.labelMedium, "Label above a value, organization name")
    TypeRole("labelSmall", type.labelSmall, "Badge, timestamp")
}

@Composable
private fun TypeRole(
    name: String,
    style: TextStyle,
    use: String,
) {
    Column(Modifier.padding(horizontal = Dimens.textHorizontalPadding, vertical = 6.dp)) {
        Text(text = "$name ${style.fontSize.value.toInt()}/${style.lineHeight.value.toInt()}", style = style)
        Text(
            text = use,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.combineAlpha(MediumEmphasisAlpha),
        )
    }
}

@Composable
private fun ColorRolesSample() = CatalogPage {
    val colors = MaterialTheme.colorScheme
    ItemGrid(minCellWidth = 150.dp) {
        ColorRole("surface", colors.surface, colors.onSurface, "Screen")
        ColorRole("surfaceContainerLow", colors.surfaceContainerLow, colors.onSurface, "Row in a list")
        ColorRole("surfaceContainer", colors.surfaceContainer, colors.onSurface, "StatusCard")
        ColorRole("surfaceContainerHigh", colors.surfaceContainerHigh, colors.onSurface, "Dialog")
        ColorRole("surfaceVariant", colors.surfaceVariant, colors.onSurfaceVariant, "Text field")
        ColorRole("primary", colors.primary, colors.onPrimary, "Main action, focus")
        ColorRole("primaryContainer", colors.primaryContainer, colors.onPrimaryContainer, "FAB, selected row")
        ColorRole("selectedContainer", colors.selectedContainer, colors.onSelectedContainer, "Row open in a pane")
        ColorRole("badgeContainer", colors.badgeContainer, colors.onTertiaryContainer, "Badge")
        ColorRole("error", colors.error, colors.onError, "Error icon, border")
        ColorRole("errorContainer", colors.errorContainer, colors.onErrorContainer, "Error note")
        ColorRole("warning", colors.warning, colors.surface, "Warning icon")
        ColorRole("warningContainer", colors.warningContainer, colors.onWarningContainer, "Warning note")
        ColorRole("ok", colors.ok, colors.surface, "Success icon")
        ColorRole("okContainer", colors.okContainer, colors.onOkContainer, "Success note")
        ColorRole("info", colors.info, colors.surface, "Info icon")
        ColorRole("infoContainer", colors.infoContainer, colors.onInfoContainer, "Info note")
    }
}

@Composable
private fun ColorRole(
    name: String,
    color: Color,
    contentColor: Color,
    use: String,
) {
    Column(
        modifier = Modifier
            .background(color, MaterialTheme.shapes.medium)
            .padding(8.dp),
    ) {
        Text(text = name, style = MaterialTheme.typography.labelMedium, color = contentColor)
        Text(text = use, style = MaterialTheme.typography.bodySmall, color = contentColor)
    }
}

@Composable
private fun SpacingSample() = CatalogPage {
    Spacing("contentPadding", Dimens.contentPadding, "Window edge to a row or a card")
    Spacing("textHorizontalPadding", Dimens.textHorizontalPadding, "Window edge to bare text")
    Spacing("fieldHorizontalPadding", Dimens.fieldHorizontalPadding, "Window edge to a text field")
    Spacing("buttonHorizontalPadding", Dimens.buttonHorizontalPadding, "Window edge to a button")
    Spacing("horizontalPadding", Dimens.horizontalPadding, "Dialog edge to its text")
    Spacing("verticalPadding", Dimens.verticalPadding, "Between blocks")
    Spacing("buttonIconPadding", Dimens.buttonIconPadding, "Icon to its label")
    Spacing("topPaddingCaption", Dimens.topPaddingCaption, "Caption below its control")
    Row(
        modifier = Modifier.padding(horizontal = Dimens.contentPadding, vertical = Dimens.verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val shapes = MaterialTheme.shapes
        Corner("small", shapes.small)
        Corner("medium", shapes.medium)
        Corner("large", shapes.large)
        Corner("extraLarge", shapes.extraLarge)
    }
    Text(
        modifier = Modifier.padding(horizontal = Dimens.textHorizontalPadding),
        text = "small: badge. medium: avatar. large: row, card, text field. extraLarge: StatusCard.",
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** A bar as wide as the padding, from the edge of the window, next to its name. */
@Composable
private fun Spacing(
    name: String,
    size: Dp,
    use: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(48.dp)) {
            Box(
                modifier = Modifier
                    .size(width = size, height = 40.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
        Column {
            Text(text = "$name ${size.value.toInt()} dp", style = MaterialTheme.typography.bodyLarge)
            Text(text = use, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun Corner(
    name: String,
    shape: Shape,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .width(64.dp)
                .height(56.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, shape),
        )
        Text(text = name, style = MaterialTheme.typography.labelMedium)
    }
}
