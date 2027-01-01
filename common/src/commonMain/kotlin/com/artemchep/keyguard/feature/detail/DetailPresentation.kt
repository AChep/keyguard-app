package com.artemchep.keyguard.feature.detail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.rememberScreenStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

internal class DetailPresentation<T>(
    val colors: MutableStateFlow<DetailColors>?,
    val content: Flow<T>,
)

/**
 * The navigation entry retains the producer and its access checks. Only the visible
 * composition collects rows. Returning starts from [initial] without replaying actions.
 */
@Composable
internal fun <T> produceDetailState(
    screen: String,
    initial: T,
    init: suspend RememberStateFlowScope.() -> Flow<T>,
): T {
    val presentation = rememberScreenStateFlow<DetailPresentation<T>?>(key = screen, initial = null) {
        flowOf(DetailPresentation(null, init().flowOn(Dispatchers.Default)))
    }
    return presentation.collectDetailState(null, initial)
}

/** Details with styled text also receive the current palette after a theme change or return. */
@Composable
internal fun <T> produceDetailState(
    screen: String,
    colors: DetailColors,
    initial: T,
    init: suspend RememberStateFlowScope.(Flow<DetailColors>) -> Flow<T>,
): T {
    val presentation = rememberScreenStateFlow<DetailPresentation<T>?>(key = screen, initial = null) {
        val palette = MutableStateFlow(colors)
        val content = init(palette).flowOn(Dispatchers.Default)
        flowOf(DetailPresentation(palette, content))
    }
    return presentation.collectDetailState(colors, initial)
}

/** Start collecting as soon as the producer arrives, without composing an intermediate loading frame. */
@Composable
internal fun <T> StateFlow<DetailPresentation<T>?>.collectDetailState(
    colors: DetailColors?,
    initial: T,
): T = key(this) {
    val currentColors by rememberUpdatedState(colors)
    if (colors != null) SideEffect { value?.colors?.value = colors }
    produceState(initial) {
        this@collectDetailState.collectLatest { presentation ->
            value = initial
            if (presentation != null) {
                currentColors?.let { presentation.colors?.value = it }
                presentation.content.collect { value = it }
            }
        }
    }.value
}
