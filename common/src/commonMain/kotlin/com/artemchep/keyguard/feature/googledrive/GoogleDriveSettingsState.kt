package com.artemchep.keyguard.feature.googledrive

import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt
import com.artemchep.keyguard.feature.auth.common.TextFieldModel

data class GoogleDriveSettingsState(
    val account: Account,
    /** A sign-in that waits for the browser, or for the platform. */
    val prompt: GoogleAuthorizationPrompt?,
    /**
     * Ends a sign-in that waits for the browser. Null otherwise, also while
     * the platform signs in with UI of its own.
     */
    val onCancelSignIn: (() -> Unit)?,
    /** The folder of the backups, or of a new database. */
    val folderName: TextFieldModel?,
    /** The name of a new database. */
    val fileName: TextFieldModel?,
    val items: Items,
    /**
     * Opens Google's file picker, to open a database that Keyguard did not
     * create. Null in the other modes, or while it can not be opened.
     */
    val onPick: (() -> Unit)?,
    /** Google's file picker, while it waits for the browser. */
    val picker: Picker?,
    val isBusy: Boolean,
    /** Null when there is nothing to save, or while it can not be saved. */
    val onSave: (() -> Unit)?,
) {
    sealed interface Account {
        /** [onSignIn] is null while a sign-in runs. */
        data class SignedOut(
            val onSignIn: (() -> Unit)?,
        ) : Account

        data class SignedIn(
            val email: String?,
            val displayName: String?,
            /** Null while a sign-in runs. */
            val onSwitch: (() -> Unit)?,
        ) : Account
    }

    data class Picker(
        /** The page to open; it is unique to each pick. */
        val url: String,
        val onCancel: () -> Unit,
    )

    /** The folders, or the databases, that Keyguard can see. */
    sealed interface Items {
        data object SignedOut : Items

        data object Loading : Items

        data class Failed(
            val message: String,
            val onRetry: () -> Unit,
        ) : Items

        data class Loaded(
            val items: List<Item>,
        ) : Items
    }

    data class Item(
        val key: String,
        val title: String,
        /** The folder of a database. */
        val text: String?,
        val isFolder: Boolean,
        val selected: Boolean,
        val onClick: () -> Unit,
    )
}
