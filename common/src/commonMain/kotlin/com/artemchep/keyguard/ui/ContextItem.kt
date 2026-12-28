package com.artemchep.keyguard.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.keyboard.KeyShortcut
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import kotlin.jvm.JvmName

/** An entry of a menu: an action, the start of a group of actions, or custom content. */
sealed interface ContextItem {
    data class Section(val title: String? = null) : ContextItem

    data class Custom(val content: @Composable () -> Unit) : ContextItem
}

/** An action in a menu or under a row. It is disabled without an [onClick]. */
data class FlatItemAction(
    val id: String? = null,
    val icon: ImageVector? = null,
    val leading: (@Composable () -> Unit)? = null,
    val trailing: (@Composable () -> Unit)? = null,
    val title: TextHolder,
    val text: TextHolder? = null,
    val type: Type? = null,
    val shortcut: KeyShortcut? = null,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val onClick: (() -> Unit)? = {},
) : ContextItem {
    companion object;

    enum class Type {
        COPY,
        DOWNLOAD,
        VIEW,
    }
}

/** The first action of the [type], if any. */
fun List<ContextItem>.firstActionOfType(type: FlatItemAction.Type): FlatItemAction? = firstNotNullOfOrNull { item ->
    (item as? FlatItemAction)?.takeIf { it.type == type }
}

inline fun buildContextItems(
    vararg items: List<ContextItem>,
    block: ContextItemBuilder.() -> Unit,
) = ContextItemBuilder(items = items).apply(block).build()

class ContextItemBuilder(vararg items: List<ContextItem>) {
    private val items = kotlin.run {
        val out = mutableListOf<ContextItem>()
        items.forEach { list ->
            if (list.isEmpty()) {
                return@forEach
            }

            val header = list.first()
            if (header !is ContextItem.Section) {
                out += ContextItem.Section()
            }

            out += list
        }
        out
    }

    inline fun section(
        title: String? = null,
        block: ContextItemBuilder.() -> Unit,
    ) {
        val sectionItems = buildContextItems(block = block)
        if (sectionItems.isEmpty()) {
            return
        }

        this += ContextItem.Section(title = title)
        this += sectionItems
    }

    operator fun plusAssign(item: ContextItem?) {
        items += item
            ?: return
    }

    operator fun plusAssign(item: Collection<ContextItem>) {
        items += item
    }

    fun build(): PersistentList<ContextItem> = sequence<ContextItem> {
        items.forEachIndexed { index, item ->
            // Skip a first item if it has no title.
            if (
                index == 0 &&
                item is ContextItem.Section &&
                item.title == null
            ) {
                return@forEachIndexed
            }

            yield(item)
        }
    }.toPersistentList()
}

@JvmName("FlatItemActionNullable")
@Suppress("ktlint:standard:function-naming")
fun CopyText.FlatItemAction(
    title: TextHolder,
    value: String?,
    shortcut: KeyShortcut? = null,
    hidden: Boolean = false,
    type: CopyText.Type = CopyText.Type.VALUE,
    id: String? = null,
) = value?.let {
    FlatItemAction(
        title = title,
        value = it,
        shortcut = shortcut,
        hidden = hidden,
        type = type,
        id = id,
    )
}

fun CopyText.FlatItemAction(
    leading: (@Composable () -> Unit)? = null,
    title: TextHolder,
    value: String,
    shortcut: KeyShortcut? = null,
    hidden: Boolean = false,
    type: CopyText.Type = CopyText.Type.VALUE,
    id: String? = null,
) = FlatItemAction(
    id = id,
    leading = leading,
    icon = Icons.Outlined.ContentCopy,
    title = title,
    text = value.takeUnless { hidden }
        ?.let(TextHolder::Value),
    shortcut = shortcut,
    type = FlatItemAction.Type.COPY,
    onClick = {
        copy(
            text = value,
            hidden = hidden,
            type = type,
        )
    },
)
