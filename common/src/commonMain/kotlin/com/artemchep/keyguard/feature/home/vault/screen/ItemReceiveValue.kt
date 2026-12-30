package com.artemchep.keyguard.feature.home.vault.screen

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.empty_value
import com.artemchep.keyguard.ui.animatedConcealedText
import com.artemchep.keyguard.ui.animation.animateContentHeight
import com.artemchep.keyguard.ui.theme.monoFontFamily
import org.jetbrains.compose.resources.stringResource

private const val VALUE_BLOCK_SIZE = 256

/** Animate just the first block. A note can fill the whole manifest, so keep the rest lazy. */
@Composable
internal fun ReceivedValue(revealed: String?) {
    val text = if (revealed == "") stringResource(Res.string.empty_value) else revealed.orEmpty()
    val blocks = remember(text) { receiveValueBlocks(text) }
    val first = remember(blocks) { AnnotatedString(blocks.first()) }
    val shown = animatedConcealedText(
        text = first,
        concealed = revealed == null,
    )
    Box(Modifier.fillMaxWidth().animateContentHeight()) {
        if (blocks.size == 1) {
            // Even a short note can have dozens of line breaks. Keep Hide and Copy in reach.
            val modifier = if (revealed != null) {
                val state = rememberScrollState()
                Modifier.valueViewport(state).verticalScroll(state)
            } else {
                Modifier
            }
            Text(shown, modifier = modifier, fontFamily = monoFontFamily)
        } else {
            val remaining = if (shown == first) blocks.lastIndex else 0
            val state = rememberLazyListState()
            LazyColumn(modifier = Modifier.valueViewport(state), state = state) {
                item { Text(shown, fontFamily = monoFontFamily) }
                items(remaining) { index ->
                    Text(blocks[index + 1], fontFamily = monoFontFamily)
                }
            }
        }
    }
}

internal fun receiveValueBlocks(text: String): List<String> = buildList {
    var start = 0
    while (text.length - start > VALUE_BLOCK_SIZE) {
        val limit = start + VALUE_BLOCK_SIZE
        // A new block already begins a new line. Prefer existing line breaks to a soft wrap.
        val line = (limit downTo start + 1).firstOrNull { text[it] == '\n' }
        if (line != null) {
            add(text.substring(start, line).removeSuffix("\r"))
            start = line + 1
        } else {
            val end = if (text[limit].isLowSurrogate()) limit - 1 else limit
            add(text.substring(start, end))
            start = end
        }
    }
    add(text.substring(start))
}

@Composable
private fun Modifier.valueViewport(state: ScrollableState) = fillMaxWidth()
    .heightIn(max = 240.dp)
    .receiveScrollIndicator(state)
    .padding(end = 8.dp)
