package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActionScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.editor.collectAutofillUris
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.component.VaultViewTotpBadge2
import com.artemchep.keyguard.feature.navigation.LocalNavigationController
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.qr.ScanQrButton
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AutofillButton
import com.artemchep.keyguard.ui.EmailFlatTextField
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.LeMOdelBottomSheet
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.PasswordFlatTextField
import com.artemchep.keyguard.ui.PasswordPwnedBadge
import com.artemchep.keyguard.ui.PasswordStrengthBadge
import com.artemchep.keyguard.ui.UsernameVariationIcon
import com.artemchep.keyguard.ui.focus.focusRequester2
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardTwoFa
import com.artemchep.keyguard.ui.markdown.MarkdownText
import com.artemchep.keyguard.ui.text.annotatedResource
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.theme.monoFontFamily
import org.jetbrains.compose.resources.stringResource

@Composable
context(editorScope: EditorScreenScope)
internal fun TitleTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Title,
    shapeState: Int,
) {
    val field by item.state.collectAsState()

    val keyboardOnNext: KeyboardActionScope.() -> Unit = run {
        val updatedFocusManager by rememberUpdatedState(LocalFocusManager.current)
        remember {
            // lambda
            {
                updatedFocusManager.moveFocus(FocusDirection.Down)
            }
        }
    }
    val focusRequester = editorScope.initialFocusRequesterEffect()
    FlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        fieldModifier = Modifier
            .focusRequester2(focusRequester),
        label = stringResource(Res.string.generic_name),
        shapeState = shapeState,
        singleLine = true,
        value = field,
        keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(
            onNext = keyboardOnNext,
        ),
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun UsernameTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Username,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    val field = state.value
    EmailFlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = stringResource(Res.string.username),
        shapeState = shapeState,
        value = field,
        leading = {
            Crossfade(
                targetState = state.type,
            ) { variation ->
                UsernameVariationIcon(
                    usernameVariation = variation,
                )
            }
        },
        trailing = {
            AutofillButton(
                key = "username",
                username = true,
                provideUris = {
                    editorScope
                        .obtainUriContext()
                },
                onValueChange = field.onSetText,
            )
        },
    )
}

internal fun EditorScreenScope.obtainUriContext() = collectAutofillUris(itemsState.value)

@OptIn(ExperimentalLayoutApi::class)
@Composable
context(editorScope: EditorScreenScope)
internal fun PasswordTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Password,
    shapeState: Int,
) = Column(modifier = modifier) {
    val field by item.state.collectAsState()
    PasswordFlatTextField(
        modifier = Modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        value = field,
        label = item.label,
        shapeState = shapeState,
        leading = {
            IconBox(
                main = Icons.Outlined.Password,
            )
        },
        trailing = {
            AutofillButton(
                key = "password",
                password = true,
                provideUris = {
                    editorScope
                        .obtainUriContext()
                },
                onValueChange = field.onSetText,
            )
        },
        content = {
            ExpandedIfNotEmpty(
                valueOrNull = Unit.takeIf { field.text.isNotEmpty() && field.error == null },
            ) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            top = 8.dp,
                            bottom = 8.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PasswordStrengthBadge(
                        password = field.text,
                    )
                    PasswordPwnedBadge(
                        password = field.text,
                    )
                }
            }
        },
    )
    Text(
        modifier = Modifier
            .padding(horizontal = Dimens.textHorizontalPadding)
            .padding(
                top = Dimens.topPaddingCaption,
                bottom = Dimens.topPaddingCaption,
            ),
        style = MaterialTheme.typography.bodyMedium,
        text = stringResource(Res.string.generator_password_note, 16),
        color = LocalContentColor.current
            .combineAlpha(alpha = MediumEmphasisAlpha),
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun TotpTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Totp,
    shapeState: Int,
) = Column(modifier = modifier) {
    val state by item.state.collectAsState()
    val field = state.value
    FlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = stringResource(Res.string.one_time_password_authenticator_key),
        shapeState = shapeState,
        value = field,
        textStyle = LocalTextStyle.current.copy(
            fontFamily = monoFontFamily,
        ),
        singleLine = true,
        maxLines = 1,
        trailing = {
            ScanQrButton(
                onValueChange = state.onScanned,
            )
        },
        leading = {
            IconBox(
                main = Icons.Outlined.KeyguardTwoFa,
            )
        },
    )
    ExpandedIfNotEmpty(
        modifier = Modifier
            .fillMaxWidth(),
        valueOrNull = state.totpToken,
    ) { totpToken ->
        Box {
            VaultViewTotpBadge2(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .padding(start = Dimens.fieldHorizontalPadding),
                copyText = state.copyText,
                totpToken = totpToken,
            )
        }
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun NoteTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Note,
    shapeState: Int,
) = Column(
    modifier = modifier,
) {
    val field by item.state.collectAsState()
    val markdown = item.markdown

    var isMarkdownRenderPopupShown by remember {
        mutableStateOf(false)
    }
    if (!markdown) {
        isMarkdownRenderPopupShown = false
    }

    FlatTextField(
        modifier = Modifier
            .padding(horizontal = Dimens.horizontalPadding),
        label = stringResource(Res.string.note),
        shapeState = shapeState,
        value = field,
        content = if (markdown) {
            // composable
            {
                ExpandedIfNotEmpty(
                    Unit.takeIf { field.text.isNotEmpty() },
                ) {
                    TextButton(
                        onClick = {
                            isMarkdownRenderPopupShown = true
                        },
                    ) {
                        Text(
                            text = stringResource(Res.string.additem_markdown_render_preview),
                        )
                    }
                }
            }
        } else {
            null
        },
        // Keep the width of long notes stable when the field gains focus.
        clearButton = false,
    )
    if (markdown) {
        val description = annotatedResource(
            Res.string.additem_markdown_note,
            stringResource(Res.string.additem_markdown_note_italic)
                .let { "*$it*" } to SpanStyle(
                fontStyle = FontStyle.Italic,
            ),
            stringResource(Res.string.additem_markdown_note_bold)
                .let { "**$it**" } to SpanStyle(
                fontWeight = FontWeight.Bold,
            ),
        )
        Row(
            modifier = Modifier
                .padding(horizontal = Dimens.textHorizontalPadding)
                .padding(top = Dimens.topPaddingCaption),
        ) {
            val navigationController = LocalNavigationController.current
            Text(
                modifier = Modifier
                    .weight(1f),
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalContentColor.current.combineAlpha(alpha = MediumEmphasisAlpha),
            )
            Spacer(
                modifier = Modifier
                    .width(16.dp),
            )
            TextButton(
                onClick = {
                    val intent = NavigationIntent.NavigateToBrowser(
                        url = "https://www.markdownguide.org/basic-syntax/",
                    )
                    navigationController.queue(intent)
                },
            ) {
                Text(
                    text = stringResource(Res.string.learn_more),
                )
            }
        }
    }
    // Inject the dropdown popup to the bottom of the
    // content.
    val onHideMarkdownRenderPopupRequest = remember {
        // lambda
        {
            isMarkdownRenderPopupShown = false
        }
    }
    LeMOdelBottomSheet(
        visible = isMarkdownRenderPopupShown,
        onDismissRequest = onHideMarkdownRenderPopupRequest,
    ) { contentPadding ->
        val verticalScrollState = rememberScrollState()
        Column(
            modifier = Modifier
                .verticalScroll(verticalScrollState)
                .padding(contentPadding),
        ) {
            Text(
                modifier = Modifier
                    .padding(
                        horizontal = Dimens.horizontalPadding,
                        vertical = 8.dp,
                    ),
                text = "Markdown",
                style = MaterialTheme.typography.titleLarge,
            )
            MarkdownText(
                modifier = Modifier
                    .padding(
                        horizontal = Dimens.horizontalPadding,
                        vertical = Dimens.verticalPadding,
                    ),
                markdown = field.text,
            )
        }
    }
}
