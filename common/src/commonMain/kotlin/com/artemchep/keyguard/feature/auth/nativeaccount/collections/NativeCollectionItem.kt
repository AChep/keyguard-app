package com.artemchep.keyguard.feature.auth.nativeaccount.collections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.nativeaccount.people.NativePeopleStack
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.LocalItemShapeState
import com.artemchep.keyguard.ui.icons.ChevronIcon

/** A collection: its name, how many items it holds, and who can read it. Opens its screen. */
@Composable
internal fun NativeCollectionItem(
    collection: NativeCollectionRowState,
    modifier: Modifier = Modifier,
    shapeState: Int = LocalItemShapeState.current,
    containerColor: Color = Color.Unspecified,
    padding: PaddingValues? = null,
    rowModifier: Modifier = Modifier,
) {
    FlatItemSimpleExpressive(
        modifier = modifier,
        rowModifier = rowModifier,
        elevation = if (containerColor == Color.Unspecified) 1.dp else 0.dp,
        backgroundColor = containerColor,
        padding = padding,
        shapeState = shapeState,
        title = {
            Text(
                text = collection.name,
            )
        },
        text = {
            Text(
                text = collection.text,
            )
        },
        trailing = {
            val readersText = collection.readersText
            if (readersText != null) {
                NativeCollectionReaders(
                    collection = collection,
                    text = readersText,
                )
                Spacer(Modifier.width(8.dp))
            }
            ChevronIcon()
        },
        onClick = collection.onClick,
    )
}

/** The avatars of who can read the [collection], which screen readers read as [text]; or only the [text]. */
@Composable
private fun NativeCollectionReaders(
    collection: NativeCollectionRowState,
    text: String,
) {
    if (collection.readers.isNotEmpty()) {
        Box(
            modifier = Modifier
                .semantics { contentDescription = text },
        ) {
            NativePeopleStack(
                avatars = collection.readers,
            )
        }
        return
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            modifier = Modifier
                .size(16.dp),
            imageVector = Icons.Outlined.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
