package com.artemchep.keyguard.feature.editor.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.model.GetPasswordResult
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.gpgkey.userids.GpgUserIdsDialog
import com.artemchep.keyguard.feature.home.vault.component.FlatItemLayoutExpressive
import com.artemchep.keyguard.feature.home.vault.component.FlatItemSimpleExpressive
import com.artemchep.keyguard.feature.home.vault.component.defaultFlatItemPaddingValues
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.AutofillButton
import com.artemchep.keyguard.ui.DisabledEmphasisAlpha
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.MediumEmphasisAlpha
import com.artemchep.keyguard.ui.icons.KeyguardGpgKey
import com.artemchep.keyguard.ui.icons.icon
import org.jetbrains.compose.resources.stringResource

@Composable
context(editorScope: EditorScreenScope)
internal fun SshKeyField(
    modifier: Modifier = Modifier,
    item: EditorItem.SshKey,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    FileDropField(
        modifier = modifier,
        containerPadding = defaultFlatItemPaddingValues(),
        fileDrop = item.fileDrop,
    ) {
        FlatItemLayoutExpressive(
            backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
            leading = icon<RowScope>(Icons.Outlined.Terminal, Icons.Outlined.Key),
            shapeState = shapeState,
            padding = PaddingValues(0.dp),
            content = {
                val fingerprint = state.keyPair?.fingerprint
                if (!fingerprint.isNullOrEmpty()) {
                    FlatItemTextContent(
                        title = {
                            Text(
                                text = fingerprint,
                            )
                        },
                    )
                } else {
                    FlatItemTextContent(
                        title = {
                            Text(
                                modifier = Modifier
                                    .alpha(DisabledEmphasisAlpha),
                                text = stringResource(Res.string.key_ssh_value_placeholder),
                            )
                        },
                    )
                }
            },
            trailing = {
                AutofillButton(
                    key = "sshKey",
                    sshKey = true,
                    provideUris = {
                        editorScope
                            .obtainUriContext()
                    },
                    onResultChange = {
                        if (it is GetPasswordResult.AsyncKey) {
                            state.onChange(it.keyPair)
                        }
                    },
                )
                IconButton(
                    onClick = state.onImport,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.FileUpload,
                        contentDescription = stringResource(
                            Res.string.key_import_title,
                            stringResource(Res.string.protocol_ssh),
                        ),
                    )
                }
            },
            enabled = true,
        )
    }
}

@Composable
context(editorScope: EditorScreenScope)
internal fun GpgKeyField(
    modifier: Modifier = Modifier,
    item: EditorItem.GpgKey,
    shapeState: Int,
) {
    val state by item.state.collectAsState()
    GpgUserIdsDialog(state.userIds)
    FileDropField(
        modifier = modifier,
        containerPadding = defaultFlatItemPaddingValues(),
        fileDrop = item.fileDrop,
    ) {
        val supportingRows = listOfNotNull(
            state.expiration
                ?.let { row -> Res.string.gpg_key_expiry_title to row },
            state.identityManagement
                ?.let { row -> Res.string.gpg_key_user_ids to row },
        )
        Column {
            FlatItemLayoutExpressive(
                backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                leading = icon<RowScope>(Icons.Outlined.KeyguardGpgKey),
                shapeState = if (supportingRows.isNotEmpty()) {
                    shapeState and ShapeState.END.inv()
                } else {
                    shapeState
                },
                padding = PaddingValues(0.dp),
                content = {
                    val fingerprint = state.gpgKey?.fingerprint
                    if (!fingerprint.isNullOrEmpty()) {
                        FlatItemTextContent(
                            title = {
                                Text(
                                    text = fingerprint,
                                )
                            },
                        )
                    } else {
                        FlatItemTextContent(
                            title = {
                                Text(
                                    modifier = Modifier
                                        .alpha(DisabledEmphasisAlpha),
                                    text = stringResource(Res.string.key_gpg_value_placeholder),
                                )
                            },
                        )
                    }
                },
                trailing = {
                    AutofillButton(
                        key = "gpgKey",
                        gpgKey = true,
                        provideUris = {
                            editorScope
                                .obtainUriContext()
                        },
                        onResultChange = if (state.enabled) {
                            {
                                if (it is GetPasswordResult.AsyncGpgKey) {
                                    state.onChange(it.gpgKey)
                                }
                            }
                        } else {
                            null
                        },
                    )
                    IconButton(
                        enabled = state.enabled,
                        onClick = state.onImport,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FileUpload,
                            contentDescription = stringResource(
                                Res.string.key_import_title,
                                stringResource(Res.string.protocol_gpg),
                            ),
                        )
                    }
                },
                enabled = state.enabled,
            )
            supportingRows.forEachIndexed { index, (titleRes, row) ->
                val rowShapeState = if (index == supportingRows.lastIndex) {
                    shapeState and ShapeState.START.inv()
                } else {
                    shapeState and ShapeState.START.inv() and ShapeState.END.inv()
                }
                FlatItemSimpleExpressive(
                    modifier = Modifier
                        .padding(top = 3.dp),
                    backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                    shapeState = rowShapeState,
                    padding = PaddingValues(0.dp),
                    title = {
                        Text(text = stringResource(titleRes))
                    },
                    text = when {
                        row.value != null -> {
                            {
                                Column {
                                    Text(text = row.value)
                                    row.text?.let { text ->
                                        Text(
                                            modifier = Modifier.alpha(MediumEmphasisAlpha),
                                            text = text,
                                        )
                                    }
                                }
                            }
                        }

                        row.text != null -> {
                            {
                                Text(
                                    modifier = Modifier.alpha(MediumEmphasisAlpha),
                                    text = row.text,
                                )
                            }
                        }

                        else -> null
                    },
                    trailing = if (row.onClick != null) {
                        {
                            Icon(
                                imageVector = Icons.Outlined.ArrowDropDown,
                                contentDescription = null,
                            )
                        }
                    } else {
                        null
                    },
                    onClick = row.onClick,
                    enabled = row.onClick != null,
                )
            }
        }
    }
}
