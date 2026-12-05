package com.artemchep.keyguard.feature.remotepicker

import arrow.core.Either
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.webdav_picker_filename_exists
import com.artemchep.keyguard.res.webdav_picker_filename_extension
import com.artemchep.keyguard.res.webdav_picker_filename_invalid
import com.artemchep.keyguard.res.webdav_picker_filename_required
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.transformLatest
import org.jetbrains.compose.resources.StringResource

internal fun remotePickerExistingNames(
    items: List<RemotePickerState.Item>,
): List<String> = items.map { item -> item.name }

internal fun <T> remotePickerDirectoryLoadFlow(
    pathFlow: Flow<String>,
    refreshFlow: Flow<Int>,
    load: suspend (String) -> Either<Throwable, T>,
): Flow<Pair<String, Loadable<Either<Throwable, T>>>> = combine(
    pathFlow,
    refreshFlow,
) { path, _ -> path }
    .transformLatest { path ->
        emit(path to Loadable.Loading)
        emit(path to Loadable.Ok(load(path)))
    }

internal fun joinRemotePickerPath(
    parent: String,
    name: String,
): String = if (parent.isEmpty()) name else "$parent/$name"

/** [ignoreCase] tells whether the storage treats names that differ only in case as the same file. */
internal fun validateRemotePickerFileName(
    fileName: String,
    existingNames: List<String>,
    ignoreCase: Boolean = true,
): RemotePickerState.FileNameError? {
    val normalized = fileName.trim()
    return when {
        normalized.isEmpty() -> RemotePickerState.FileNameError.Required
        normalized == "." ||
                normalized == ".." ||
                '/' in normalized ||
                '\\' in normalized ->
            RemotePickerState.FileNameError.Invalid

        !normalized.endsWith(KEEPASS_DATABASE_EXTENSION, ignoreCase = true) ->
            RemotePickerState.FileNameError.ExtensionRequired

        existingNames.any { name -> name.equals(normalized, ignoreCase = ignoreCase) } ->
            RemotePickerState.FileNameError.AlreadyExists

        else -> null
    }
}

/** The message of a file name error, with its format arguments. */
internal fun RemotePickerState.FileNameError.messageRes(): Pair<StringResource, Array<Any>> = when (this) {
    RemotePickerState.FileNameError.Required ->
        Res.string.webdav_picker_filename_required to emptyArray()

    RemotePickerState.FileNameError.Invalid ->
        Res.string.webdav_picker_filename_invalid to emptyArray()

    RemotePickerState.FileNameError.ExtensionRequired ->
        Res.string.webdav_picker_filename_extension to arrayOf(KEEPASS_DATABASE_EXTENSION)

    RemotePickerState.FileNameError.AlreadyExists ->
        Res.string.webdav_picker_filename_exists to emptyArray()
}

internal fun isRemotePickerFileSelectable(
    mode: RemotePickerMode,
    fileName: String,
): Boolean =
    mode == RemotePickerMode.OpenKeePassDatabase &&
            fileName.endsWith(KEEPASS_DATABASE_EXTENSION, ignoreCase = true)

internal const val DEFAULT_REMOTE_PICKER_DATABASE_NAME = "database.kdbx"
const val KEEPASS_DATABASE_EXTENSION = ".kdbx"
