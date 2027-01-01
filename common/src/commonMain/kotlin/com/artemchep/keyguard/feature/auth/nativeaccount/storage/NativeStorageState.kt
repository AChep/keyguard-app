package com.artemchep.keyguard.feature.auth.nativeaccount.storage

import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncState

internal sealed interface NativeStorageState {
    data object Loading : NativeStorageState
    data object Unavailable : NativeStorageState

    class Failed(val retry: () -> Unit) : NativeStorageState

    class Content(
        val usage: NativeAccountSyncState.Storage,
        val downloads: NativeAttachmentDownloads,
        val choose: ((NativeAttachmentDownloads) -> Unit)?,
        val cache: String?,
        val clear: (() -> Unit)?,
        val files: List<File>,
        val more: (() -> Unit)?,
        val busy: Boolean = false,
    ) : NativeStorageState

    class File(
        val id: String,
        val title: String,
        val size: String,
        val text: String,
        val item: String?,
        val view: (() -> Unit)?,
        val clear: (() -> Unit)?,
    )
}
