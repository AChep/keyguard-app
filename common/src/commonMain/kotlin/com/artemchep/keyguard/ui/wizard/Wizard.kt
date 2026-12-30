package com.artemchep.keyguard.ui.wizard

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.navigation.LocalNavigationNodeFinishing
import com.artemchep.keyguard.feature.navigation.NavigationBackButton
import com.artemchep.keyguard.feature.navigation.NavigationIcon
import com.artemchep.keyguard.platform.leNavigationBars
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.ui.FabScope
import com.artemchep.keyguard.ui.FabState
import com.artemchep.keyguard.ui.KeyguardLoadingIndicator
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.ScaffoldLazyColumn
import com.artemchep.keyguard.ui.focus.arrowKeyFocusNavigation
import com.artemchep.keyguard.ui.focus.focusOnDialogOpen
import com.artemchep.keyguard.ui.focus.rememberScaffoldContentFocus
import com.artemchep.keyguard.ui.scaffoldContentWindowInsets
import com.artemchep.keyguard.ui.screenMaxWidth
import com.artemchep.keyguard.ui.screenMaxWidthCompact
import com.artemchep.keyguard.ui.surface.LocalSurfaceColor
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.toolbar.LargeToolbar
import com.artemchep.keyguard.ui.toolbar.SmallToolbar
import com.artemchep.keyguard.ui.toolbar.util.ToolbarBehavior
import org.jetbrains.compose.resources.stringResource

/**
 * A screen that shows one step of a multi-step flow at a time.
 * The [content] of a step starts with a [WizardHeading]; a `null`
 * [step] shows a loading indicator. The primary action is either
 * a [bottomBar] or a floating action button.
 * The [compactToolbar] follows the [WizardLayout] around it. Use a
 * null [title] if the step provides its own navigation controls.
 *
 * In keyboard input mode a step that opens focuses its selected
 * choice, else its first control, else the [WizardBottomBar] action.
 * The arrow keys move focus, except in a focused text field.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T : Any> WizardScaffold(
    title: String?,
    step: T?,
    navigationIcon: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit = {},
    floatingActionState: State<FabState?> = rememberUpdatedState(newValue = null),
    floatingActionButton: @Composable FabScope.() -> Unit = {},
    listVerticalArrangement: Arrangement.Vertical = Arrangement.Top,
    compactToolbar: Boolean = LocalCompactWizard.current,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    val scrollBehavior = ToolbarBehavior.behavior()
    val listState = remember(step) { LazyListState() }
    val primaryFocus = remember { FocusRequester() }
    // The list lies under the bars, so an arrow key search
    // from a bar passes over it. The bars point at the step.
    val stepsFocus = remember { FocusRequester() }
    val hasContent = step != null
    ScaffoldLazyColumn(
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            // For the toolbar and the bottom bar.
            .arrowKeyFocusNavigation(afterChildren = true),
        expressive = true,
        topAppBarScrollBehavior = scrollBehavior,
        listState = listState,
        insetList = LocalCompactWizard.current,
        // The column of a step is narrow and in the middle.
        maxContentWidth = Dp.Unspecified,
        listVerticalArrangement = listVerticalArrangement,
        contentFocus = rememberScaffoldContentFocus(stepsFocus, enabled = hasContent),
        topBar = {
            if (title != null) {
                if (compactToolbar) {
                    SmallToolbar(
                        title = { WizardCompactHeading(title) },
                        navigationIcon = navigationIcon,
                        scrollBehavior = scrollBehavior,
                    )
                } else {
                    LargeToolbar(
                        title = { Text(title) },
                        navigationIcon = navigationIcon,
                        scrollBehavior = scrollBehavior,
                    )
                }
            }
        },
        bottomBar = {
            CompositionLocalProvider(LocalWizardPrimaryFocus provides primaryFocus) {
                bottomBar()
            }
        },
        floatingActionState = floatingActionState,
        floatingActionButton = floatingActionButton,
    ) {
        item("wizard") {
            WizardColumn {
                if (step == null) {
                    WizardLoading(stringResource(Res.string.loading))
                } else {
                    WizardSteps(
                        step = step,
                        stepsFocus = stepsFocus,
                        primaryFocus = primaryFocus,
                        content = content,
                    )
                }
            }
        }
    }
}

/**
 * The [content] of the current [step], faded in. Each step focuses
 * itself when it opens, see [WizardStepFocusEffect].
 */
@Composable
private fun <T : Any> WizardSteps(
    step: T,
    stepsFocus: FocusRequester,
    primaryFocus: FocusRequester,
    content: @Composable ColumnScope.(T) -> Unit,
) {
    Crossfade(
        modifier = Modifier
            // Up enters it at its bottom, Down at its top.
            .focusRequester(stepsFocus)
            .focusGroup(),
        targetState = step,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "wizard_step",
    ) { currentStep ->
        val stepFocus = remember { WizardStepFocus(FocusRequester()) }
        CompositionLocalProvider(LocalWizardStepFocus provides stepFocus) {
            Column(
                modifier = Modifier
                    .arrowKeyFocusNavigation(afterChildren = true)
                    .focusRequester(stepFocus.group)
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(Dimens.verticalPadding),
            ) {
                content(currentStep)
            }
        }
        // The outgoing step stays composed while it fades out.
        WizardStepFocusEffect(
            stepFocus = stepFocus,
            current = currentStep == step,
            primaryFocus = primaryFocus,
        )
    }
}

/**
 * Focuses the step once each time it becomes [current], in keyboard
 * input mode only: its selected choice, else its first control, else
 * the [primaryFocus] action.
 */
@Composable
private fun WizardStepFocusEffect(
    stepFocus: WizardStepFocus,
    current: Boolean,
    primaryFocus: FocusRequester,
) {
    val finishing = LocalNavigationNodeFinishing.current
    val inputModeManager = LocalInputModeManager.current
    // Once per time the step becomes current: content that stops
    // finishing, after a cancelled Back gesture, keeps its focus.
    var requested by remember { mutableStateOf(false) }
    LaunchedEffect(current, finishing) {
        if (!current) {
            requested = false
            return@LaunchedEffect
        }
        if (finishing || requested) return@LaunchedEffect
        requested = true
        // A step is placed by the layout that
        // comes after its composition.
        withFrameNanos { }
        if (inputModeManager.inputMode != InputMode.Keyboard) return@LaunchedEffect
        val focused = stepFocus.selectedChoice?.requestFocus() == true ||
            // Enter picks the top-left control. Down would pick a small
            // button at the end of a text field, as its center is nearer.
            stepFocus.group.requestFocus(FocusDirection.Enter)
        if (!focused) primaryFocus.requestFocus()
    }
}

/**
 * Goes to the previous step, or leaves the
 * screen when [onBack] is `null`.
 */
@Composable
fun WizardBackButton(
    onBack: (() -> Unit)?,
    enabled: Boolean = true,
) {
    val focusManager = LocalFocusManager.current
    if (onBack == null) {
        NavigationIcon()
    } else {
        NavigationBackButton(enabled = enabled) {
            focusManager.clearFocus()
            onBack()
        }
    }
}

@Composable
fun WizardColumn(
    maxContentWidth: Dp = if (LocalCompactWizard.current) screenMaxWidth else screenMaxWidthCompact,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = maxContentWidth).fillMaxWidth()
                .padding(vertical = if (LocalCompactWizard.current) 8.dp else Dimens.verticalPadding),
            content = content,
        )
    }
}

/**
 * The primary action of a step, disabled
 * while [onClick] is `null`, with optional
 * [guidance] above it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun WizardBottomBar(
    text: String,
    onClick: (() -> Unit)?,
    loading: Boolean = false,
    modifier: Modifier = Modifier,
    tonal: Boolean = false,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    icon: ImageVector? = null,
    colors: ButtonColors? = null,
    maxContentWidth: Dp = if (LocalCompactWizard.current) screenMaxWidth else screenMaxWidthCompact,
    secondaryAction: (@Composable (Modifier) -> Unit)? = null,
    guidance: @Composable ColumnScope.() -> Unit = {},
) {
    val focusManager = LocalFocusManager.current
    val primaryFocus = LocalWizardPrimaryFocus.current
    Surface(
        modifier = modifier
            .background(LocalSurfaceColor.current)
            .windowInsetsPadding(WindowInsets.leNavigationBars),
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth().windowInsetsPadding(
                scaffoldContentWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ),
        ) {
            WizardColumn(maxContentWidth) {
                guidance()
                val focus = primaryFocus?.let { Modifier.focusRequester(it) } ?: Modifier
                val button = @Composable { buttonModifier: Modifier ->
                    Button(
                        modifier = buttonModifier,
                        shapes = ButtonDefaults.shapes(),
                        colors = colors ?: wizardButtonColors(tonal),
                        enabled = onClick != null,
                        onClick = {
                            focusManager.clearFocus()
                            onClick?.invoke()
                        },
                    ) {
                        if (loading) {
                            KeyguardLoadingIndicator(modifier = Modifier.size(ButtonDefaults.IconSize))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        } else if (icon != null) {
                            val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.35f)
                            Icon(icon, null, modifier = Modifier.size(ButtonDefaults.IconSize * scale))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        }
                        Text(text, textAlign = TextAlign.Center)
                    }
                }
                val padding = Modifier.fillMaxWidth().padding(horizontal = Dimens.buttonHorizontalPadding)
                if (secondaryAction == null) {
                    button(padding.then(focus))
                } else {
                    // Enter must never approve a request just because the step opened.
                    WizardDecision(padding) {
                        secondaryAction(focus)
                        button(Modifier)
                    }
                }
            }
        }
    }
}

@Composable
private fun wizardButtonColors(tonal: Boolean): ButtonColors {
    val disabled = MaterialTheme.colorScheme.onSurface.copy(alpha = MediumEmphasisAlpha)
    return if (tonal) {
        ButtonDefaults.filledTonalButtonColors(disabledContentColor = disabled)
    } else {
        ButtonDefaults.buttonColors(disabledContentColor = disabled)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WizardSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(modifier = modifier, shapes = ButtonDefaults.shapes(), onClick = onClick) {
        Text(text, textAlign = TextAlign.Center)
    }
}

/** Share spare room between two buttons. Stack them if either label would wrap. */
@Composable
private fun WizardDecision(
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier) { (secondary, primary), constraints ->
        val gap = 8.dp.roundToPx()
        val width = constraints.maxWidth
        val secondaryWidth = secondary.maxIntrinsicWidth(Constraints.Infinity)
        val primaryWidth = primary.maxIntrinsicWidth(Constraints.Infinity)
        val extra = width - gap - secondaryWidth - primaryWidth
        val stacked = extra < 0
        val first = if (stacked) width else secondaryWidth + extra / 2
        val second = if (stacked) width else width - first - gap
        val a = secondary.measure(Constraints.fixedWidth(first))
        val b = primary.measure(Constraints.fixedWidth(second))
        val height = if (stacked) a.height + gap + b.height else maxOf(a.height, b.height)
        layout(width, height) {
            a.placeRelative(0, 0)
            b.placeRelative(width - b.width, height - b.height)
        }
    }
}

/**
 * Asks to confirm leaving a wizard
 * with unsaved choices.
 */
@Composable
fun WizardDiscardDialog(
    title: String,
    text: String,
    action: String,
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = onDiscard) { Text(action) }
        },
        dismissButton = {
            TextButton(
                modifier = Modifier.focusOnDialogOpen(),
                onClick = onDismiss,
            ) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}
