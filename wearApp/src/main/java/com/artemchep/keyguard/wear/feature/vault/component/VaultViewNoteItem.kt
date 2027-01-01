package com.artemchep.keyguard.wear.feature.vault.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import com.artemchep.keyguard.feature.home.vault.component.rememberVisibilityState
import com.artemchep.keyguard.feature.home.vault.component.requestVisibility
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.hidden
import com.artemchep.keyguard.res.hide_secure_note
import com.artemchep.keyguard.res.reveal_secure_note
import com.artemchep.keyguard.ui.markdown.MarkdownText
import com.artemchep.keyguard.wear.ui.ProxyMaterial3Styles
import com.artemchep.keyguard.wear.ui.WearListCard
import com.artemchep.keyguard.wear.ui.surfaceTransformation
import org.jetbrains.compose.resources.stringResource

@Composable
fun WearVaultViewNoteItem(
    modifier: Modifier = Modifier,
    item: VaultViewItem.Note,
    transformation: SurfaceTransformation? = null,
) {
    val visibility = item.visibility
    val state = rememberVisibilityState(visibility)
    if (visibility.hidden) {
        WearListCard(
            modifier = modifier,
            title = { Text(stringResource(Res.string.hidden)) },
            transformation = transformation,
        )
        return
    }
    Column(
        modifier = modifier
            .surfaceTransformation(transformation)
            .padding(
                horizontal = 16.dp,
                vertical = 4.dp,
            ),
    ) {
        if (visibility.concealed) {
            val visible = state.value.value
            WearListCard(
                title = {
                    Text(stringResource(if (visible) Res.string.hide_secure_note else Res.string.reveal_secure_note))
                },
                onClick = { state.requestVisibility(visibility, !visible) },
            )
            if (!visible) return@Column
        }
        ProxyMaterial3Styles {
            SelectionContainer {
                when (val content = item.content) {
                    is VaultViewItem.Note.Content.Markdown -> {
                        MarkdownText(
                            markdown = content.document,
                        )
                    }

                    is VaultViewItem.Note.Content.Text -> {
                        Text(content.text)
                    }
                }
            }
        }
    }
}
