package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.home.vault.component.CompactVaultItem
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.defaultFlatItemPaddingValues
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.FlatTextField
import com.artemchep.keyguard.ui.FlatTextFieldBadge
import com.artemchep.keyguard.ui.OptionsButton
import com.artemchep.keyguard.ui.UrlFlatTextField
import com.artemchep.keyguard.ui.buildContextItems
import com.artemchep.keyguard.ui.icons.IconBox
import com.artemchep.keyguard.ui.icons.KeyguardAttachment
import com.artemchep.keyguard.ui.icons.KeyguardWebsite
import com.artemchep.keyguard.ui.icons.icon
import com.artemchep.keyguard.ui.theme.Dimens
import com.artemchep.keyguard.ui.theme.combineAlpha
import com.artemchep.keyguard.ui.util.HorizontalDivider
import org.jetbrains.compose.resources.stringResource

@Composable
context(editorScope: EditorScreenScope)
internal fun UrlTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Url,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    val field = state.text
    UrlFlatTextField(
        modifier = modifier
            .padding(horizontal = Dimens.fieldHorizontalPadding),
        label = state.label ?: stringResource(Res.string.uri),
        placeholder = state.placeholder,
        shapeState = shapeState,
        value = field,
        leading = item.decoration?.leading() ?: {
            IconBox(
                main = Icons.Outlined.KeyguardWebsite,
            )
        },
        trailing = {
            val actions = remember(
                state.options,
                item.options,
            ) {
                buildContextItems(
                    state.options.asContextItems(),
                    item.options.asContextItems(),
                ) {
                    // Do nothing.
                }
            }
            OptionsButton(
                actions = actions,
            )
        },
        content = {
            ExpandedIfNotEmpty(
                valueOrNull = state.matchTypeTitle,
            ) { matchType ->
                FlatTextFieldBadge(
                    type = TextFieldModel.Vl.Type.INFO,
                    text = matchType,
                )
            }
        },
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun AttachmentTextField(
    modifier: Modifier = Modifier,
    item: EditorItem.Attachment,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    FileDropField(
        modifier = modifier,
        containerPadding = defaultFlatItemPaddingValues(),
        fileDrop = item.fileDrop,
    ) {
        FlatTextField(
            modifier = Modifier,
            label = stringResource(Res.string.file),
            shapeState = shapeState,
            placeholder = stringResource(Res.string.file_name_placeholder),
            value = state.name,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Text,
            ),
            singleLine = true,
            maxLines = 1,
            leading = {
                Box {
                    Icon(
                        imageVector = Icons.Outlined.KeyguardAttachment,
                        contentDescription = null,
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .background(
                                MaterialTheme.colorScheme.tertiaryContainer,
                                MaterialTheme.shapes.extraSmall,
                            ),
                    ) {
                        if (state.synced) {
                            Icon(
                                modifier = Modifier
                                    .size(16.dp)
                                    .padding(1.dp),
                                imageVector = Icons.Outlined.CloudDone,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                contentDescription = null,
                            )
                        }
                        if (!state.synced) {
                            Icon(
                                modifier = Modifier
                                    .size(16.dp)
                                    .padding(1.dp),
                                imageVector = Icons.Outlined.FileUpload,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                contentDescription = null,
                            )
                        }
                    }
                }
            },
            content = {
                ExpandedIfNotEmpty(
                    valueOrNull = state.size,
                ) { fileSize ->
                    Column {
                        Spacer(Modifier.height(8.dp))
                        HorizontalDivider()
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = fileSize,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            },
            trailing = {
                OptionsButton(
                    actions = item.options.asContextItems(),
                )
            },
        )
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun LinkField(
    modifier: Modifier = Modifier,
    item: EditorItem.Link,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    val presentation = state.presentation
    if (presentation != null) {
        CompactVaultItem(
            modifier = modifier,
            item = presentation,
            shapeState = shapeState,
            trailing = {
                OptionsButton(
                    actions = item.options.asContextItems(),
                )
            },
            enabled = true,
        )
        return
    }

    FlatItemLayoutExpressive(
        modifier = modifier,
        shapeState = shapeState,
        content = {
            FlatItemTextContent(
                title = {
                    Text(
                        text = stringResource(Res.string.cipher_link_unavailable_title),
                        color = LocalContentColor.current
                            .combineAlpha(DisabledEmphasisAlpha),
                    )
                },
                text = {
                    Text(
                        text = state.link?.remoteCipherId.orEmpty(),
                        color = LocalContentColor.current
                            .combineAlpha(DisabledEmphasisAlpha),
                    )
                },
            )
        },
        trailing = {
            OptionsButton(
                actions = item.options.asContextItems(),
            )
        },
        enabled = true,
    )
}

@Composable
context(editorScope: EditorScreenScope)
internal fun PasskeyField(
    modifier: Modifier = Modifier,
    item: EditorItem.Passkey,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    FlatItemLayoutExpressive(
        modifier = modifier,
        leading = icon<RowScope>(Icons.Outlined.Key),
        shapeState = shapeState,
        content = {
            val passkey = state.passkey
            if (passkey != null) {
                FlatItemTextContent(
                    title = {
                        val userName = passkey.userDisplayName
                        if (userName != null) {
                            Text(
                                text = userName,
                            )
                        }
                    },
                    text = {
                        val rpName = passkey.rpName
                        Text(
                            text = rpName
                                ?: stringResource(Res.string.empty_value),
                            color = if (rpName != null) {
                                LocalContentColor.current
                            } else {
                                LocalContentColor.current
                                    .combineAlpha(DisabledEmphasisAlpha)
                            },
                        )
                    },
                )
            } else {
                FlatItemTextContent(
                    title = {
                        Text(
                            text = stringResource(Res.string.passkey),
                        )
                    },
                )
            }
        },
        trailing = {
            OptionsButton(
                actions = item.options.asContextItems(),
            )
        },
        enabled = true,
    )
}
