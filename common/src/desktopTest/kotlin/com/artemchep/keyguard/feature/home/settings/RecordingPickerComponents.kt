@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.artemchep.keyguard.feature.home.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.feature.home.settings.component.SettingIi
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.withScene
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds

/** Renders the settings as the pane does, and keeps the dropdown of the picker. */
internal class RecordingPickerComponents : SettingPaneComponents by SettingPaneComponentsDefault {
    var dropdown: List<ContextItem> = emptyList()

    /** The options of the dropdown. */
    val actions: List<FlatItemAction>
        get() = dropdown.filterIsInstance<FlatItemAction>()

    /** The ids of the options the dropdown offers, without the [prefix]. */
    fun optionIds(prefix: String): List<String> = actions
        .map { it.idWithout(prefix) }

    /** The ids of the options the dropdown marks as selected, without the [prefix]. */
    fun selectedIds(prefix: String): List<String> = actions
        .filter { it.selected }
        .map { it.idWithout(prefix) }

    private fun FlatItemAction.idWithout(prefix: String) = assertNotNull(id)
        .removePrefix(prefix)

    @Composable
    override fun KgPicker(
        icon: ImageVector?,
        subIcon: ImageVector?,
        title: @Composable (RowScope.() -> Unit),
        titleText: String,
        text: @Composable (RowScope.() -> Unit)?,
        trailing: @Composable (RowScope.() -> Unit)?,
        footer: @Composable (ColumnScope.() -> Unit)?,
        dropdown: List<ContextItem>,
    ) {
        this.dropdown = dropdown
        SettingPaneComponentsDefault.KgPicker(
            icon = icon,
            subIcon = subIcon,
            title = title,
            titleText = titleText,
            text = text,
            trailing = trailing,
            footer = footer,
            dropdown = dropdown,
        )
    }
}

/** Renders the [item] in a scene, recording the dropdown of its picker. */
internal fun withPicker(
    item: SettingIi,
    test: ImageComposeScene.(RecordingPickerComponents) -> Unit,
) {
    val components = RecordingPickerComponents()
    withScene({
        CompositionLocalProvider(LocalSettingPaneComponents provides components) {
            item.content()
        }
    }) {
        test(components)
    }
}

/** The next value the provider sent, failing if none comes. */
internal suspend fun <T> Channel<T>.next(): T = withTimeout(10.seconds) { receive() }
