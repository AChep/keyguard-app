package com.artemchep.keyguard.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import arrow.core.andThen

/** The scope of the content of a [KeyguardDropdownMenu]. [onDismissRequest] closes the menu. */
interface DropdownScope : ColumnScope {
    val onDismissRequest: () -> Unit
}

fun DropdownScope.dismissOnClick(block: () -> Unit) = block.andThen { onDismissRequest() }

class DropdownScopeImpl(
    parent: ColumnScope,
    override val onDismissRequest: () -> Unit,
) : DropdownScope,
    ColumnScope by parent

/** Shows the first [maxItems] of the [list] and, if there are more, a row that shows the rest. */
@Composable
fun <T> ColumnScope.DropdownMenuExpandableContainer(
    dropdownScope: DropdownScope,
    list: List<T>,
    maxItems: Int = 4,
    render: @Composable (T) -> Unit,
) {
    var maximized by remember {
        mutableStateOf(false)
    }
    list.forEachIndexed { i, el ->
        if (!maximized) {
            if (i == maxItems) {
                dropdownScope.DropdownMenuItemFlatLayout(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = 8.dp,
                        )
                        .clip(MaterialTheme.shapes.medium)
                        .clickable {
                            maximized = true
                        },
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        modifier = Modifier
                            .padding(1.dp)
                            .size(18.dp),
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = null,
                    )
                }
            }
            if (i >= maxItems) {
                return@forEachIndexed
            }
        }
        render(el)
    }
}
