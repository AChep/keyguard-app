package com.artemchep.keyguard.feature.filepicker

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.artemchep.keyguard.common.io.runCatchingNonFatal
import com.artemchep.keyguard.res.error_file_access_unavailable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.platform.recordException
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.error_failed_open_app_for
import com.artemchep.keyguard.ui.CollectedEffect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

@Composable
actual fun FilePickerEffect(
    flow: Flow<FilePickerIntent<*>>,
) {
    val state = remember {
        MutableStateFlow<FilePickerIntent<*>?>(null)
    }

    val context by rememberUpdatedState(LocalContext.current)
    val showMessage: ShowMessage = koinInject()

    fun takePersistableUriPermission(
        intent: FilePickerIntent<*>,
        uri: android.net.Uri,
    ) {
        val persistable = when (intent) {
            is FilePickerIntent.NewDocument -> intent.persistableUriPermission
            is FilePickerIntent.OpenDocument -> intent.persistableUriPermission
            is FilePickerIntent.OpenDirectory -> intent.persistableUriPermission
        }
        if (!persistable) {
            return
        }

        var flags = 0
        val readUriPermission = when (intent) {
            is FilePickerIntent.NewDocument -> intent.readUriPermission
            is FilePickerIntent.OpenDocument -> intent.readUriPermission
            is FilePickerIntent.OpenDirectory -> intent.readUriPermission
        }
        val writeUriPermission = when (intent) {
            is FilePickerIntent.NewDocument -> intent.writeUriPermission
            is FilePickerIntent.OpenDocument -> intent.writeUriPermission
            is FilePickerIntent.OpenDirectory -> intent.writeUriPermission
        }
        if (readUriPermission) flags =
            flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (writeUriPermission) flags =
            flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        flags.takeIf { f -> f != 0 }
            ?.also { f ->
                context.contentResolver
                    .takePersistableUriPermission(uri, f)
            }
    }

    val pickerError by rememberUpdatedState(
        stringResource(Res.string.error_file_access_unavailable),
    )

    fun selected(intent: FilePickerIntent<FilePickerResult?>, uri: android.net.Uri?, directory: Boolean) {
        val info = uri?.let {
            runCatchingNonFatal {
                takePersistableUriPermission(intent, it)
                if (directory) context.toDirectoryPickerResult(it) else context.toFilePickerResult(it)
            }.getOrElse {
                showMessage.copy(
                    ToastMessage(
                        type = ToastMessage.Type.ERROR,
                        title = pickerError,
                    ),
                )
                null
            }
        }
        intent.onResult(info)
    }

    //
    // Open document
    //

    val openDocumentLauncher = run {
        val contract = remember {
            object : ActivityResultContracts.OpenDocument() {
                override fun createIntent(context: Context, input: Array<String>): Intent =
                    super.createIntent(context, input).apply {
                        val initialUri = (state.value as? FilePickerIntent.OpenDocument)?.initialUri
                        if (initialUri != null) {
                            putExtra(DocumentsContract.EXTRA_INITIAL_URI, initialUri.toUri())
                        }
                    }
            }
        }
        rememberLauncherForActivityResult(contract = contract) { uri ->
            val intent = state.value as? FilePickerIntent.OpenDocument
                ?: run {
                    val message = ToastMessage(
                        title = "Failed to select a file",
                        text = "App does not have an active observer to handle the result correctly.",
                    )
                    showMessage.copy(message)
                    return@rememberLauncherForActivityResult
                }

            selected(intent, uri, directory = false)
        }
    }

    //
    // New document
    //

    val newDocumentLauncher = run {
        val contract = remember {
            ActivityResultContracts.CreateDocument()
        }
        rememberLauncherForActivityResult(contract = contract) { uri ->
            val intent = state.value as? FilePickerIntent.NewDocument
                ?: run {
                    val message = ToastMessage(
                        title = "Failed to select a file",
                        text = "App does not have an active observer to handle the result correctly.",
                    )
                    showMessage.copy(message)
                    return@rememberLauncherForActivityResult
                }

            val info = uri?.let { uri ->
                takePersistableUriPermission(intent, uri)
                context.toFilePickerResult(
                    uri = uri,
                    size = null,
                ).copy(created = true)
            }
            intent.onResult(info)
        }
    }

    //
    // Open directory
    //

    val openDirectoryLauncher = run {
        val contract = remember {
            ActivityResultContracts.OpenDocumentTree()
        }
        rememberLauncherForActivityResult(contract = contract) { uri ->
            val intent = state.value as? FilePickerIntent.OpenDirectory
                ?: run {
                    val message = ToastMessage(
                        title = "Failed to select a folder",
                        text = "App does not have an active observer to handle the result correctly.",
                    )
                    showMessage.copy(message)
                    return@rememberLauncherForActivityResult
                }

            selected(intent, uri, directory = true)
        }
    }

    CollectedEffect(flow) { intent ->
        state.value = intent

        try {
            when (intent) {
                is FilePickerIntent.NewDocument -> {
                    newDocumentLauncher.launch(intent.fileName)
                }

                is FilePickerIntent.OpenDocument -> {
                    val mimeTypes = run {
                        // On Android that MIME type doesn't do anything, showing no
                        // available files if asked.
                        val isKeePass = FilePickerMime.KEEPASS_KDBX in intent.mimeTypes ||
                                FilePickerMime.KEEPASS_GENERIC in intent.mimeTypes
                        if (isKeePass) {
                            return@run FilePickerIntent.mimeTypesAll
                        }

                        intent.mimeTypes
                    }
                    openDocumentLauncher.launch(mimeTypes)
                }

                is FilePickerIntent.OpenDirectory -> {
                    openDirectoryLauncher.launch(intent.initialUri?.toUri())
                }
            }
        } catch (e: ActivityNotFoundException) {
            // Some devices do not ship a document provider UI, so there
            // is no activity to handle the system file picker request.
            recordException(e)
            state.value = null

            val message = ToastMessage(
                type = ToastMessage.Type.ERROR,
                title = getString(Res.string.error_failed_open_app_for),
            )
            showMessage.copy(message)
            // Complete the request, so the caller does
            // not wait for the result forever.
            when (intent) {
                is FilePickerIntent.NewDocument -> intent.onResult(null)
                is FilePickerIntent.OpenDocument -> intent.onResult(null)
                is FilePickerIntent.OpenDirectory -> intent.onResult(null)
            }
        }
    }
}
