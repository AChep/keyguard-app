package com.artemchep.keyguard.feature.attachments.compose

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Launch
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import com.artemchep.keyguard.feature.attachments.SelectableItemState
import com.artemchep.keyguard.feature.attachments.model.AttachmentItem
import com.artemchep.keyguard.feature.dragout.compose.dragOutArea
import com.artemchep.keyguard.feature.dragout.compose.dragOutHandle
import com.artemchep.keyguard.feature.dragout.model.DragOutSource
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.component.FlatDropdownSimpleExpressive
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.ContextItem
import com.artemchep.keyguard.ui.ExpandedIfNotEmpty
import com.artemchep.keyguard.ui.ExpandedIfNotEmptyForRow
import com.artemchep.keyguard.ui.FlatDropdown
import com.artemchep.keyguard.ui.FlatItemAction
import com.artemchep.keyguard.ui.firstActionOfType
import com.artemchep.keyguard.ui.FlatItemTextContent
import com.artemchep.keyguard.ui.focus.rememberTrailingFocusLink
import com.artemchep.keyguard.ui.icons.AttachmentIcon
import com.artemchep.keyguard.ui.theme.info
import com.artemchep.keyguard.ui.theme.infoContainer
import com.artemchep.keyguard.ui.theme.ok
import com.artemchep.keyguard.ui.theme.okContainer
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemAttachment(
    modifier: Modifier,
    item: AttachmentItem,
    shapeState: Int,
    drag: DragOutSource? = null,
) {
    val downloadStatusState = item.statusState.collectAsState()
    val selectableState = item.selectableState.collectAsState()
    val actionsState = item.actionsState.collectAsState()
    ItemAttachmentLayout(
        modifier = modifier,
        contentModifier = Modifier.dragOutArea(
            source = drag,
            enabled = !selectableState.value.selecting,
        ),
        iconModifier = Modifier.dragOutHandle(
            source = drag,
            enabled = !selectableState.value.selecting,
        ),
        name = item.name,
        size = item.size,
        shapeState = shapeState,
        dropdown = actionsState.value,
        previewUrlProvider = { downloadStatusState.value.previewUrl },
        downloadedProvider = {
            downloadStatusState.value is AttachmentItem.Status.Downloaded
        },
        selectableState = selectableState,
        content = {
            val dragPreparing = drag?.preparing?.collectAsState()?.value == true
            if (dragPreparing) {
                Text(stringResource(Res.string.attachment_drag_preparing), style = MaterialTheme.typography.labelSmall)
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            ExpandedIfNotEmpty(
                // If the download progress does not exist then
                // do not show the visuals.
                valueOrNull = downloadStatusState.value as? AttachmentItem.Status.Loading,
            ) { downloadProgress ->
                Column {
                    Spacer(
                        modifier = Modifier
                            .height(8.dp),
                    )
                    AttachmentProgress(
                        downloaded = downloadProgress.downloaded,
                        total = downloadProgress.total,
                    )
                }
            }
            ExpandedIfNotEmpty(
                // If the download progress does not exist then
                // do not show the visuals.
                valueOrNull = downloadStatusState.value as? AttachmentItem.Status.Failed,
            ) { downloadFailed ->
                FlowRow(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    AttachmentStatusChip(
                        icon = Icons.Outlined.ErrorOutline,
                        text = stringResource(Res.string.file_status_downloading_failed),
                        contentColor = MaterialTheme.colorScheme.error,
                        backgroundColor = MaterialTheme.colorScheme.errorContainer,
                    )
                    ExpandedIfNotEmptyForRow(
                        valueOrNull = Unit.takeIf { downloadFailed.autoResume },
                    ) {
                        AttachmentStatusChip(
                            icon = Icons.Outlined.Info,
                            text = stringResource(Res.string.file_status_auto_resume),
                            contentColor = MaterialTheme.colorScheme.info,
                            backgroundColor = MaterialTheme.colorScheme.infoContainer,
                        )
                    }
                }
            }
            ExpandedIfNotEmpty(
                valueOrNull = downloadStatusState.value
                    .takeIf { it is AttachmentItem.Status.PendingUpload },
            ) {
                AttachmentStatusChip(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                    icon = Icons.Outlined.Info,
                    text = stringResource(Res.string.file_status_pending_upload),
                    contentColor = MaterialTheme.colorScheme.info,
                    backgroundColor = MaterialTheme.colorScheme.infoContainer,
                )
            }
            val offlineStatus = item.offlineState?.collectAsState()?.value
            ExpandedIfNotEmpty(
                valueOrNull = offlineStatus as? OfflineAttachmentStatus.Saving,
            ) { saving ->
                Column(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                ) {
                    Text(
                        text = stringResource(Res.string.file_status_saving_offline),
                        style = MaterialTheme.typography.labelSmall,
                    )
                    AttachmentProgress(
                        downloaded = saving.downloaded,
                        total = saving.total,
                    )
                }
            }
            ExpandedIfNotEmpty(
                valueOrNull = offlineStatus as? OfflineAttachmentStatus.WaitingForNetwork,
            ) {
                AttachmentStatusChip(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                    icon = Icons.Outlined.Schedule,
                    text = stringResource(Res.string.file_status_waiting_for_unmetered_network),
                    contentColor = MaterialTheme.colorScheme.info,
                    backgroundColor = MaterialTheme.colorScheme.infoContainer,
                )
            }
            ExpandedIfNotEmpty(
                valueOrNull = offlineStatus as? OfflineAttachmentStatus.Available,
            ) {
                AttachmentStatusChip(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                    icon = Icons.Outlined.OfflinePin,
                    text = stringResource(Res.string.file_status_available_offline),
                    contentColor = MaterialTheme.colorScheme.ok,
                    backgroundColor = MaterialTheme.colorScheme.okContainer,
                )
            }
            ExpandedIfNotEmpty(
                valueOrNull = offlineStatus as? OfflineAttachmentStatus.Failed,
            ) {
                AttachmentStatusChip(
                    modifier = Modifier
                        .padding(
                            top = 4.dp,
                        ),
                    icon = Icons.Outlined.ErrorOutline,
                    text = stringResource(Res.string.file_status_saving_offline_failed),
                    contentColor = MaterialTheme.colorScheme.error,
                    backgroundColor = MaterialTheme.colorScheme.errorContainer,
                )
            }
        },
    )
}

@Composable
private fun AttachmentProgress(
    downloaded: Long?,
    total: Long?,
) {
    // An empty total has no ratio: it would be NaN.
    val downloadedRatio = if (
        downloaded != null &&
        total != null &&
        total > 0L
    ) {
        val p = downloaded.toDouble() / total.toDouble()
        p.toFloat().coerceIn(0f..1f)
    } else {
        null
    }
    Row(
        modifier = Modifier
            .heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val downloadedHumanReadable = downloaded?.let(::humanReadableByteCountSI)
        ExpandedIfNotEmptyForRow(
            valueOrNull = downloadedHumanReadable,
        ) { text ->
            Text(
                modifier = Modifier
                    .widthIn(min = 64.dp)
                    .padding(end = 8.dp)
                    .animateContentSize(),
                text = text,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Crossfade(
            targetState = downloadedRatio != null,
        ) { hasProgress ->
            if (hasProgress) {
                val updatedProgressState = remember {
                    mutableStateOf(0f)
                }
                if (downloadedRatio != null) {
                    updatedProgressState.value =
                        downloadedRatio
                }
                val p = animateFloatAsState(updatedProgressState.value)
                LinearProgressIndicator(
                    progress = { p.value },
                    modifier = Modifier
                        .fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun AttachmentStatusChip(
    modifier: Modifier = Modifier,
    icon: ImageVector,
    text: String,
    contentColor: Color,
    backgroundColor: Color,
) {
    Row(
        modifier = modifier
            .background(
                backgroundColor,
                MaterialTheme.shapes.small,
            )
            .padding(
                start = 4.dp,
                top = 4.dp,
                bottom = 4.dp,
                end = 4.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            modifier = Modifier
                .size(14.dp),
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            modifier = Modifier,
            text = text,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun ItemAttachmentLayout(
    modifier: Modifier,
    iconModifier: Modifier = Modifier,
    contentModifier: Modifier = Modifier,
    name: String,
    size: String? = null,
    shapeState: Int,
    dropdown: List<ContextItem>,
    previewUrlProvider: @Composable () -> String?,
    downloadedProvider: @Composable () -> Boolean,
    selectableState: State<SelectableItemState>,
    content: (@Composable () -> Unit)? = null,
) {
    val selectable = selectableState.value
    val selected = selectable.selected
    val backgroundColor =
        if (selectable.selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            Color.Unspecified
        }
    val onLaunchAction = remember(dropdown) {
        dropdown.firstActionOfType(FlatItemAction.Type.VIEW)
    }
    val onDownloadAction = remember(dropdown) {
        dropdown.firstActionOfType(FlatItemAction.Type.DOWNLOAD)
    }
    // A selection hides the buttons. The row is a focus target
    // only if it has a menu to open or a click handler.
    val focusLink = rememberTrailingFocusLink(
        enabled = !selectable.selecting &&
            (dropdown.isNotEmpty() || selectable.onClick != null),
        linked = listOf(
            onLaunchAction?.onClick != null,
            onDownloadAction?.onClick != null,
        ),
    )
    val (launchModifier, downloadModifier) = focusLink.buttons
    FlatDropdownSimpleExpressive(
        modifier = modifier,
        backgroundColor = backgroundColor,
        shapeState = shapeState,
        content = {
            Column(modifier = contentModifier) {
                FlatItemTextContent(
                    title = {
                        Text(
                            text = name,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    text = if (size != null) {
                        // composable
                        {
                            Text(
                                text = size,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        null
                    },
                )
                content?.invoke()
            }
        },
        leading = {
            Box(modifier = iconModifier) {
                val url = previewUrlProvider()
                val downloaded = downloadedProvider()
                AttachmentIcon(
                    uri = url,
                    name = name,
                    encrypted = false,
                )
                Row(
                    modifier = Modifier
                        .offset(x = 6.dp, y = 6.dp)
                        .align(Alignment.BottomEnd),
                ) {
                    AnimatedVisibility(
                        visible = downloaded,
                        enter = fadeIn() + scaleIn(),
                        exit = scaleOut() + fadeOut(),
                    ) {
                        Icon(
                            modifier = Modifier
                                .background(
                                    MaterialTheme.colorScheme.tertiaryContainer,
                                    MaterialTheme.shapes.extraSmall,
                                )
                                .size(16.dp)
                                .padding(1.dp),
                            imageVector = Icons.Outlined.DownloadDone,
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                            contentDescription = null,
                        )
                    }
                }
            }
        },
        trailing = {
            Crossfade(
                targetState = selectable.selecting,
            ) {
                if (it) {
                    Checkbox(
                        modifier = Modifier
                            .sizeIn(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ),
                        checked = selected,
                        onCheckedChange = null,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .sizeIn(
                                minWidth = 48.dp,
                                minHeight = 48.dp,
                            ),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ExpandedIfNotEmptyForRow(
                            valueOrNull = onLaunchAction,
                        ) { action ->
                            val onCopy = action.onClick
                            IconButton(
                                modifier = launchModifier,
                                enabled = onCopy != null,
                                onClick = {
                                    onCopy?.invoke()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Launch,
                                    contentDescription = null,
                                )
                            }
                        }

                        ExpandedIfNotEmptyForRow(
                            valueOrNull = onDownloadAction,
                        ) { action ->
                            val onCopy = action.onClick
                            IconButton(
                                modifier = downloadModifier,
                                enabled = onCopy != null,
                                onClick = {
                                    onCopy?.invoke()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Download,
                                    contentDescription = null,
                                )
                            }
                        }
                    }
                }
            }
        },
        dropdown = dropdown,
        onClick = selectable.onClick,
        onLongClick = selectable.onLongClick,
        enabled = true,
        rowModifier = focusLink.row,
    )
}
