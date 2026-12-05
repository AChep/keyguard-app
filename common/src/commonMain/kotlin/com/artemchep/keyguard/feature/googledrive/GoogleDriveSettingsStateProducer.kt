package com.artemchep.keyguard.feature.googledrive

import androidx.compose.runtime.Composable
import arrow.core.Either
import com.artemchep.keyguard.common.exception.GoogleDrivePickerException
import com.artemchep.keyguard.common.exception.GoogleDriveSignInException
import com.artemchep.keyguard.common.exception.KeePassFileAlreadyExistsException
import com.artemchep.keyguard.common.io.attempt
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.GoogleDriveLocation
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorization
import com.artemchep.keyguard.common.service.googledrive.GoogleAuthorizationPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleBrowserPrompt
import com.artemchep.keyguard.common.service.googledrive.GoogleDriveAuthService
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePicker
import com.artemchep.keyguard.common.service.googledrive.GoogleDrivePickerTexts
import com.artemchep.keyguard.common.usecase.ListGoogleDriveItems
import com.artemchep.keyguard.common.usecase.PrepareGoogleDriveLocation
import com.artemchep.keyguard.core.store.bitwarden.OAuthAccount
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.loading.getErrorReadableMessage
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.remotepicker.DEFAULT_REMOTE_PICKER_DATABASE_NAME
import com.artemchep.keyguard.feature.remotepicker.RemotePickerState
import com.artemchep.keyguard.feature.remotepicker.messageRes
import com.artemchep.keyguard.feature.remotepicker.validateRemotePickerFileName
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.google_drive_settings_folder_default_backups
import com.artemchep.keyguard.res.google_drive_settings_folder_default_databases
import com.artemchep.keyguard.res.google_drive_settings_folder_required
import com.artemchep.keyguard.res.sso_browser_success
import com.artemchep.keyguard.res.google_drive_picker_failed
import com.artemchep.keyguard.res.google_drive_picker_loading
import com.artemchep.keyguard.res.google_drive_picker_title
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeout
import org.koin.compose.currentKoinScope
import kotlin.time.Duration.Companion.minutes

@Composable
fun produceGoogleDriveSettingsState(
    route: GoogleDriveSettingsRoute,
    transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
): GoogleDriveSettingsState = with(currentKoinScope()) {
    produceGoogleDriveSettingsState(
        route = route,
        transmitter = transmitter,
        authService = get(),
        picker = get(),
        listItems = get(),
        prepareLocation = get(),
    )
}

@Composable
fun produceGoogleDriveSettingsState(
    route: GoogleDriveSettingsRoute,
    transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
    authService: GoogleDriveAuthService,
    picker: GoogleDrivePicker,
    listItems: ListGoogleDriveItems,
    prepareLocation: PrepareGoogleDriveLocation,
): GoogleDriveSettingsState = produceScreenState(
    key = "google_drive_settings",
    initial = GoogleDriveSettingsState(
        account = GoogleDriveSettingsState.Account.SignedOut(onSignIn = null),
        prompt = null,
        onCancelSignIn = null,
        folderName = null,
        fileName = null,
        items = GoogleDriveSettingsState.Items.SignedOut,
        onPick = null,
        picker = null,
        isBusy = false,
        onSave = null,
    ),
    args = arrayOf(
        route,
        authService,
        picker,
        listItems,
        prepareLocation,
    ),
) {
    googleDriveSettingsStateProducer(
        route = route,
        transmitter = transmitter,
        authService = authService,
        picker = picker,
        listItems = listItems,
        prepareLocation = prepareLocation,
    )
}

/** What the screen picks. */
internal enum class GoogleDriveSettingsMode {
    /** A folder for backups. */
    Folder,
    OpenDatabase,
    CreateDatabase,
}

internal fun GoogleDriveSettingsRoute.Args.mode(): GoogleDriveSettingsMode = when (purpose) {
    GoogleDriveSettingsRoute.Purpose.Folder -> GoogleDriveSettingsMode.Folder
    GoogleDriveSettingsRoute.Purpose.KeePassDatabase -> when (keePassMode) {
        GoogleDriveSettingsRoute.KeePassMode.Open -> GoogleDriveSettingsMode.OpenDatabase
        GoogleDriveSettingsRoute.KeePassMode.Create -> GoogleDriveSettingsMode.CreateDatabase
    }
}

private data class GoogleDriveSettingsInput(
    val folderNameCell: TextCell,
    val fileNameCell: TextCell,
    /** The folder that the user tapped, if any. */
    val pickedFolder: ListGoogleDriveItems.Item?,
    /** A name that turned out to be taken on save. */
    val takenFileName: String?,
) {
    val folderName: String
        get() = folderNameCell.text

    val fileName: String
        get() = fileNameCell.text

    /** The tapped folder, while the name still matches it. */
    val pickedFolderId: String?
        get() = pickedFolder
            ?.takeIf { it.name == folderName.trim() }
            ?.id
}

private sealed interface GoogleDriveItemsLoad {
    data object SignedOut : GoogleDriveItemsLoad

    data object Loading : GoogleDriveItemsLoad

    data class Failed(
        val message: String,
    ) : GoogleDriveItemsLoad

    data class Loaded(
        val items: List<ListGoogleDriveItems.Item>,
    ) : GoogleDriveItemsLoad
}

suspend fun RememberStateFlowScope.googleDriveSettingsStateProducer(
    route: GoogleDriveSettingsRoute,
    transmitter: RouteResultTransmitter<GoogleDriveSettingsResult>,
    authService: GoogleDriveAuthService,
    picker: GoogleDrivePicker,
    listItems: ListGoogleDriveItems,
    prepareLocation: PrepareGoogleDriveLocation,
): Flow<GoogleDriveSettingsState> = GoogleDriveSettingsModel(
    scope = this,
    args = route.args,
    onComplete = { location ->
        transmitter(GoogleDriveSettingsResult(location))
        navigatePopSelf()
    },
    authService = authService,
    picker = picker,
    listItems = listItems,
    prepareLocation = prepareLocation,
).stateFlow()

private class GoogleDriveSettingsModel(
    private val scope: RememberStateFlowScope,
    private val args: GoogleDriveSettingsRoute.Args,
    private val onComplete: (GoogleDriveLocation) -> Unit,
    private val authService: GoogleDriveAuthService,
    private val picker: GoogleDrivePicker,
    private val listItems: ListGoogleDriveItems,
    private val prepareLocation: PrepareGoogleDriveLocation,
) {
    private val mode = args.mode()
    private val signInExecutor = scope.screenExecutor()
    private val saveExecutor = scope.screenExecutor()
    private val pickExecutor = scope.screenExecutor()
    private val accountSink = MutableStateFlow(args.account)
    private val promptSink = MutableStateFlow<GoogleAuthorizationPrompt?>(null)
    private val pickerSink = MutableStateFlow<GoogleDriveSettingsState.Picker?>(null)
    private val refreshSink = MutableStateFlow(0)
    private val pickedFolderSink = MutableStateFlow<ListGoogleDriveItems.Item?>(null)
    private val takenFileNameSink = MutableStateFlow<String?>(null)

    private val folderNameHandle = textHandle("google_drive.folder_name", args.folderName)
        .takeIf { mode != GoogleDriveSettingsMode.OpenDatabase }
    private val fileNameHandle = textHandle(
        id = "google_drive.file_name",
        text = args.fileName.ifBlank { DEFAULT_REMOTE_PICKER_DATABASE_NAME },
    ).takeIf { mode == GoogleDriveSettingsMode.CreateDatabase }

    private val onSignIn = {
        signInExecutor.execute(ioEffect { signIn() })
        Unit
    }

    suspend fun stateFlow(): Flow<GoogleDriveSettingsState> {
        if (folderNameHandle != null && folderNameHandle.sink.value.text.isBlank()) {
            folderNameHandle.setText(
                scope.translate(
                    if (mode == GoogleDriveSettingsMode.Folder) {
                        Res.string.google_drive_settings_folder_default_backups
                    } else {
                        Res.string.google_drive_settings_folder_default_databases
                    },
                ),
            )
        }
        val texts = GoogleDriveSettingsTexts(
            folderRequired = scope.translate(Res.string.google_drive_settings_folder_required),
            fileName = RemotePickerState.FileNameError.entries.associateWith { error ->
                val (res, args) = error.messageRes()
                scope.translate(res, *args)
            },
            picker = GoogleDrivePickerTexts(
                title = scope.translate(Res.string.google_drive_picker_title),
                loading = scope.translate(Res.string.google_drive_picker_loading),
                done = scope.translate(Res.string.sso_browser_success),
                failed = scope.translate(Res.string.google_drive_picker_failed),
            ),
        )
        val busyFlow = combine(
            signInExecutor.isExecutingFlow,
            saveExecutor.isExecutingFlow,
            pickExecutor.isExecutingFlow,
        ) { signingIn, saving, picking -> signingIn || saving || picking }
        val promptsFlow = combine(promptSink, pickerSink, ::GoogleDriveSettingsPrompts)
        return combine(
            accountSink,
            promptsFlow,
            itemsFlow(),
            inputFlow(),
            busyFlow,
        ) { account, prompts, load, input, busy ->
            toState(account, prompts, load, input, busy, texts)
        }
    }

    private suspend fun signIn() {
        // The account chooser shows also for a single account, so that the
        // user sees which account the location uses.
        val prompt = authService.newPrompt(selectAccount = true)
        promptSink.value = prompt
        try {
            val authorization = prompt.awaitAuthorization()
                ?: return
            // The browser is done, and the exchange can not be cancelled;
            // the screen stays busy meanwhile.
            promptSink.value = null
            val account = authService.signIn(authorization)
            if (account.providerAccountId != accountSink.value?.providerAccountId) {
                pickedFolderSink.value = null
            }
            accountSink.value = account
        } finally {
            promptSink.value = null
            prompt.cancel()
        }
    }

    private fun onOpen(
        account: OAuthAccount,
        item: ListGoogleDriveItems.Item,
    ) {
        val location = GoogleDriveLocation.File(
            account = account,
            fileId = item.id,
            fileName = item.name,
            parentId = item.parentId,
            pathHint = item.parentName
                ?.let { "$it/${item.name}" }
                ?: item.name,
        )
        onComplete(location)
    }

    private fun onPick(
        account: OAuthAccount,
        texts: GoogleDrivePickerTexts,
    ) {
        val io = ioEffect {
            try {
                val location = withTimeout(PICK_TIMEOUT) {
                    picker.pick(
                        account = account,
                        texts = texts,
                        // The screen stays busy while the picked file is marked.
                        onOutcome = { pickerSink.value = null },
                    ) { url, cancel ->
                        pickerSink.value = GoogleDriveSettingsState.Picker(url = url, onCancel = cancel)
                    }
                }
                location?.let(onComplete)
            } catch (_: TimeoutCancellationException) {
                // The page has not reported how it ended.
                throw GoogleDrivePickerException()
            } finally {
                pickerSink.value = null
            }
        }
        pickExecutor.execute(io)
    }

    private fun onSave(
        account: OAuthAccount,
        input: GoogleDriveSettingsInput,
    ) {
        val folderName = input.folderName.trim()
        val fileName = input.fileName.trim()
        val request = when (mode) {
            GoogleDriveSettingsMode.Folder -> PrepareGoogleDriveLocation.Request.Folder(
                account = account,
                folderId = input.pickedFolderId,
                folderName = folderName,
            )

            GoogleDriveSettingsMode.CreateDatabase -> PrepareGoogleDriveLocation.Request.NewDatabase(
                account = account,
                folderId = input.pickedFolderId,
                folderName = folderName,
                fileName = fileName,
            )

            GoogleDriveSettingsMode.OpenDatabase -> return
        }
        val io = ioEffect {
            val location = try {
                prepareLocation(request).bind()
            } catch (e: KeePassFileAlreadyExistsException) {
                takenFileNameSink.value = fileName
                throw e
            }
            onComplete(location)
        }
        saveExecutor.execute(io)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun itemsFlow(): Flow<GoogleDriveItemsLoad> {
        val kind = if (mode == GoogleDriveSettingsMode.OpenDatabase) {
            ListGoogleDriveItems.Kind.Databases
        } else {
            ListGoogleDriveItems.Kind.Folders
        }
        return combine(accountSink, refreshSink) { account, _ -> account }
            .transformLatest { account ->
                if (account == null) {
                    emit(GoogleDriveItemsLoad.SignedOut)
                    return@transformLatest
                }
                emit(GoogleDriveItemsLoad.Loading)
                val result = listItems(ListGoogleDriveItems.Request(account, kind))
                    .attempt()
                    .bind()
                val load = when (result) {
                    is Either.Left -> GoogleDriveItemsLoad.Failed(
                        message = getErrorReadableMessage(result.value, scope).title,
                    )

                    is Either.Right -> GoogleDriveItemsLoad.Loaded(result.value)
                }
                emit(load)
            }
    }

    private fun inputFlow(): Flow<GoogleDriveSettingsInput> = combine(
        folderNameHandle?.sink ?: flowOf(TextCell(text = "")),
        fileNameHandle?.sink ?: flowOf(TextCell(text = "")),
        pickedFolderSink,
        takenFileNameSink,
    ) { folderName, fileName, pickedFolder, takenFileName ->
        GoogleDriveSettingsInput(
            folderNameCell = folderName,
            fileNameCell = fileName,
            pickedFolder = pickedFolder,
            takenFileName = takenFileName,
        )
    }

    private fun toState(
        account: OAuthAccount?,
        prompts: GoogleDriveSettingsPrompts,
        load: GoogleDriveItemsLoad,
        input: GoogleDriveSettingsInput,
        busy: Boolean,
        texts: GoogleDriveSettingsTexts,
    ): GoogleDriveSettingsState {
        val folderNameMissing = folderNameHandle != null && input.folderName.isBlank()
        val fileNameError = fileNameHandle?.let {
            validateRemotePickerFileName(
                fileName = input.fileName,
                existingNames = listOfNotNull(input.takenFileName),
                ignoreCase = false,
            )
        }
        val savable = account
            ?.takeIf {
                !busy &&
                    mode != GoogleDriveSettingsMode.OpenDatabase &&
                    !folderNameMissing &&
                    fileNameError == null
            }
        val pickable = account
            ?.takeIf { !busy && mode == GoogleDriveSettingsMode.OpenDatabase && picker.isAvailable }
        return GoogleDriveSettingsState(
            account = accountState(account, busy),
            prompt = prompts.authorization,
            onCancelSignIn = prompts.onCancelAuthorization,
            folderName = folderNameHandle?.toModel(
                cell = input.folderNameCell,
                error = texts.folderRequired.takeIf { folderNameMissing },
                editable = !busy,
            ),
            fileName = fileNameHandle?.toModel(
                cell = input.fileNameCell,
                error = fileNameError?.let(texts.fileName::get),
                editable = !busy,
            ),
            items = load.toItems(
                mode = mode,
                input = input,
                onRetry = { refreshSink.value += 1 },
                onFolder = { folder ->
                    pickedFolderSink.value = folder
                    folderNameHandle?.setText(folder.name)
                },
                onDatabase = { database ->
                    account?.let { onOpen(it, database) }
                },
            ),
            onPick = pickable?.let { pickableAccount ->
                {
                    onPick(pickableAccount, texts.picker)
                }
            },
            picker = prompts.picker,
            isBusy = busy,
            onSave = savable?.let { savableAccount ->
                {
                    onSave(savableAccount, input)
                }
            },
        )
    }

    private fun accountState(
        account: OAuthAccount?,
        busy: Boolean,
    ): GoogleDriveSettingsState.Account = if (account != null) {
        GoogleDriveSettingsState.Account.SignedIn(
            email = account.email,
            displayName = account.displayName,
            onSwitch = onSignIn.takeUnless { busy },
        )
    } else {
        GoogleDriveSettingsState.Account.SignedOut(
            onSignIn = onSignIn.takeUnless { busy },
        )
    }
}

/** The texts of the screen, translated once. */
private class GoogleDriveSettingsTexts(
    val folderRequired: String,
    val fileName: Map<RemotePickerState.FileNameError, String>,
    val picker: GoogleDrivePickerTexts,
)

/** What waits for the browser, or for the platform. */
private data class GoogleDriveSettingsPrompts(
    val authorization: GoogleAuthorizationPrompt?,
    val picker: GoogleDriveSettingsState.Picker?,
) {
    /**
     * Ends a sign-in that waits for the browser; the sign-in then returns
     * without an error. The platform shows UI of its own to end its sign-in.
     */
    val onCancelAuthorization: (() -> Unit)?
        get() = (authorization as? GoogleBrowserPrompt)?.let { prompt -> prompt::cancel }
}

private fun textHandle(
    id: String,
    text: String,
) = TextFieldHandle(
    sink = MutableStateFlow(TextCell(text = text)),
    id = id,
)

/** A model of the [cell], which the input combined with the rest of the state. */
private fun TextFieldHandle.toModel(
    cell: TextCell,
    error: String?,
    editable: Boolean,
) = TextFieldModel(
    id = id,
    text = cell.text,
    textRevision = cell.revision,
    error = error,
    onChange = this::onChange.takeIf { editable },
    onSetText = this::setText,
)

private fun GoogleDriveItemsLoad.toItems(
    mode: GoogleDriveSettingsMode,
    input: GoogleDriveSettingsInput,
    onRetry: () -> Unit,
    onFolder: (ListGoogleDriveItems.Item) -> Unit,
    onDatabase: (ListGoogleDriveItems.Item) -> Unit,
): GoogleDriveSettingsState.Items = when (this) {
    GoogleDriveItemsLoad.SignedOut -> GoogleDriveSettingsState.Items.SignedOut
    GoogleDriveItemsLoad.Loading -> GoogleDriveSettingsState.Items.Loading
    is GoogleDriveItemsLoad.Failed -> GoogleDriveSettingsState.Items.Failed(
        message = message,
        onRetry = onRetry,
    )

    is GoogleDriveItemsLoad.Loaded -> {
        val isDatabase = mode == GoogleDriveSettingsMode.OpenDatabase
        val pickedFolderId = input.pickedFolderId
        val folderName = input.folderName.trim()
        GoogleDriveSettingsState.Items.Loaded(
            items = items.map { item ->
                GoogleDriveSettingsState.Item(
                    key = item.id,
                    title = item.name,
                    text = item.parentName,
                    isFolder = !isDatabase,
                    // Without a tapped folder, every folder of the name is
                    // a match; the oldest one is used.
                    selected = !isDatabase && if (pickedFolderId != null) {
                        item.id == pickedFolderId
                    } else {
                        item.name == folderName
                    },
                    onClick = if (isDatabase) {
                        { onDatabase(item) }
                    } else {
                        { onFolder(item) }
                    },
                )
            },
        )
    }
}


/** Waits for the sign-in; null if the user has closed it. */
private suspend fun GoogleAuthorizationPrompt.awaitAuthorization(): GoogleAuthorization? = try {
    withTimeout(SIGN_IN_TIMEOUT) {
        result.await()
    }
} catch (e: TimeoutCancellationException) {
    throw GoogleDriveSignInException(e)
} catch (_: CancellationException) {
    // Only the prompt is cancelled, not the sign-in.
    currentCoroutineContext().ensureActive()
    null
}

private val SIGN_IN_TIMEOUT = 5.minutes

private val PICK_TIMEOUT = 10.minutes
