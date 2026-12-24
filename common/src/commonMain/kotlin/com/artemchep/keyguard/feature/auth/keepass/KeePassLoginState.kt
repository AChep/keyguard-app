package com.artemchep.keyguard.feature.auth.keepass

import arrow.optics.optics
import com.artemchep.keyguard.feature.auth.bitwarden.BitwardenLoginEvent
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.platform.parcelize.LeParcelable
import com.artemchep.keyguard.platform.parcelize.LeParcelize
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

@optics
data class KeePassLoginState(
    val dbFileState: StateFlow<FileItem>,
    val keyFileState: StateFlow<FileItem>,
    val databaseLocationState: StateFlow<DatabaseLocation>,
    val password: StateFlow<TextFieldModel>,
    val actionState: StateFlow<Action?>,
    val tabsState: StateFlow<Tabs>,
    val sideEffects: SideEffect = SideEffect(),
    val isLoading: Boolean = false,
    val editor: com.artemchep.keyguard.feature.editor.EditorState = com.artemchep.keyguard.feature.editor.EditorState(),
    val onLoginClick: (() -> Unit)? = null,
) {
    companion object;

    data class Action(
        val onClick: () -> Unit,
    )

    data class Tabs(
        val items: ImmutableList<KeePassLoginType>,
    )

    data class DatabaseLocation(
        val type: Type,
        val items: ImmutableList<Item>,
    ) {
        enum class Type {
            Local,
            WebDav,
            S3,
            GoogleDrive,
        }

        data class Item(
            val type: Type,
            val title: TextHolder,
            val checked: Boolean,
            val onClick: (() -> Unit)?,
        )
    }

    @LeParcelize
    @Serializable
    data class WebDav(
        val url: String,
        val username: String?,
        val password: String?,
    ) : LeParcelable

    @LeParcelize
    @Serializable
    data class S3(
        val endpoint: String?,
        val region: String?,
        val bucket: String,
        val key: String,
        val accessKeyId: String,
        val secretAccessKey: String,
        val pathStyle: Boolean,
    ) : LeParcelable

    data class FileItem(
        val onClick: () -> Unit,
        val onClear: (() -> Unit)? = null,
        val file: File? = null,
    ) {
        @LeParcelize
        @Serializable
        data class File(
            val uri: String,
            val name: String?,
            val size: Long?,
            val accessToken: String? = null,
        ) : LeParcelable
    }

    data class SideEffect(
        val filePickerIntentFlow: Flow<FilePickerIntent<*>> = emptyFlow(),
        val onSuccessFlow: Flow<Unit> = emptyFlow(),
        val onErrorFlow: Flow<BitwardenLoginEvent.Error> = emptyFlow(),
    ) {
        companion object
    }
}
