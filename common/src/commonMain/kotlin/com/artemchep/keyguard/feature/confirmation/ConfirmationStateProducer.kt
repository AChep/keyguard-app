package com.artemchep.keyguard.feature.confirmation

import androidx.compose.runtime.Composable
import com.artemchep.keyguard.common.model.Loadable
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.common.util.flow.EventFlow
import com.artemchep.keyguard.common.util.flow.combineToList
import com.artemchep.keyguard.feature.auth.common.TextCell
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.filepicker.FilePickerIntent
import com.artemchep.keyguard.feature.filepicker.droppedFileCopies
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.add.AddState
import com.artemchep.keyguard.feature.home.vault.add.attachment.SkeletonAttachment
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultHandler
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.navigatePopSelf
import com.artemchep.keyguard.feature.navigation.state.produceScreenState
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import org.jetbrains.compose.resources.StringResource
import org.koin.compose.currentKoinScope

@Composable
fun confirmationState(
    args: ConfirmationRoute.Args,
    transmitter: RouteResultTransmitter<ConfirmationResult>,
): ConfirmationState = with(currentKoinScope()) {
    confirmationState(
        args = args,
        transmitter = transmitter,
        windowCoroutineScope = get(),
        fileService = get(),
    )
}

@Composable
fun confirmationState(
    args: ConfirmationRoute.Args,
    transmitter: RouteResultTransmitter<ConfirmationResult>,
    windowCoroutineScope: WindowCoroutineScope,
    fileService: FileService,
): ConfirmationState = produceScreenState(
    key = "confirmation",
    initial = ConfirmationState(
        sideEffects = ConfirmationState.SideEffects(),
        items = if (args.items.isEmpty()) {
            Loadable.Ok(emptyList())
        } else Loadable.Loading,
    ),
    args = arrayOf(
        windowCoroutineScope,
    ),
) {
    confirmationStateProducer(
        args = args,
        transmitter = transmitter,
        fileService = fileService,
    )
}

// Keep the state flows and their session-scoped callbacks in one lifecycle scope.
@Suppress("CyclomaticComplexMethod", "LongMethod")
suspend fun RememberStateFlowScope.confirmationStateProducer(
    args: ConfirmationRoute.Args,
    transmitter: RouteResultTransmitter<ConfirmationResult>,
    fileService: FileService,
): Flow<ConfirmationState> {
    val resultHandler = RouteResultHandler(transmitter)
    // A dropped copy goes once the dialog no longer holds it,
    // unless the dialog confirms it to the caller.
    val droppedFiles = droppedFileCopies(fileService)
    screenScope.coroutineContext.job.invokeOnCompletion {
        resultHandler.complete(ConfirmationResult.Deny)
    }

    fun createItemKey(key: String) = "item.$key"

    val filePickerIntentSink = EventFlow<FilePickerIntent<*>>()

    val sideEffects = ConfirmationState.SideEffects(
        filePickerIntentFlow = filePickerIntentSink,
    )

    // Branch on the item type before creating the sink. `args.items` is a
    // List<Item<Any?>>, so a shared sink would persist Any? -- which is not
    // bundle-compatible -- and would need an unchecked cast per branch.
    val itemsFlow = args.items
        .map { item ->
            when (item) {
                is ConfirmationRoute.Args.Item.StringItem -> {
                    val handle = if (item.ephemeral) {
                        TextFieldHandle(
                            sink = MutableStateFlow(TextCell(item.value)),
                            id = createItemKey(item.key),
                        ).also { handle ->
                            screenScope.coroutineContext.job.invokeOnCompletion { handle.setText("") }
                        }
                    } else {
                        textFieldHandle(
                            key = createItemKey(item.key),
                            initial = item.value,
                        )
                    }
                    var initialError = item.initialError
                    handle.sink.map { cell ->
                        if (cell.text != item.value || cell.revision != 0) initialError = null
                        confirmationStringItem(
                            item = item,
                            cell = cell,
                            handle = handle,
                            initialError = initialError,
                        )
                    }
                }

                is ConfirmationRoute.Args.Item.BooleanItem -> {
                    val sink = mutablePersistedFlow(createItemKey(item.key)) {
                        item.value
                    }
                    sink.map { value ->
                        ConfirmationState.Item.BooleanItem(
                            key = item.key,
                            title = item.title,
                            text = item.text,
                            textMaxLines = item.textMaxLines,
                            value = value,
                            enabled = item.enabled,
                            onChange = sink::value::set,
                        )
                    }
                }

                is ConfirmationRoute.Args.Item.EnumItem -> {
                    val sink = mutablePersistedFlow(createItemKey(item.key)) {
                        item.value
                    }
                    sink.map { value ->
                        ConfirmationState.Item.EnumItem(
                            key = item.key,
                            value = value,
                            enabled = item.enabled,
                            title = item.title,
                            leading = item.leading,
                            description = item.description,
                            menu = item.menu
                                ?.let { menu ->
                                    ConfirmationState.Item.EnumItem.Menu(
                                        empty = value == menu.emptyKey,
                                    )
                                },
                            items = item.items
                                .map { el ->
                                    ConfirmationState.Item.EnumItem.Item(
                                        key = el.key,
                                        title = el.title,
                                        text = el.text,
                                        selected = el.key == value,
                                        onClick = { sink.value = el.key }.takeIf { item.enabled },
                                    )
                                },
                            doc = item.docs[value]
                                ?.let { doc ->
                                    ConfirmationState.Item.EnumItem.Doc(
                                        text = doc.text,
                                        onLearnMore = if (doc.url != null) {
                                            // lambda
                                            {
                                                val intent =
                                                    NavigationIntent.NavigateToBrowser(doc.url)
                                                navigate(intent)
                                            }
                                        } else {
                                            null
                                        },
                                    )
                                },
                        )
                    }
                }

                is ConfirmationRoute.Args.Item.FileItem -> {
                    val sink = mutablePersistedFlow(createItemKey(item.key)) {
                        item.value
                    }
                    sink.value?.let { droppedFiles.hold(it.uri) }

                    fun setFile(file: ConfirmationRoute.Args.Item.FileItem.File?) {
                        val old = sink.value
                        sink.value = file
                        file?.let { droppedFiles.hold(it.uri) }
                        if (old != null && old.uri != file?.uri) {
                            droppedFiles.release(old.uri)
                        }
                    }

                    sink.map { value ->
                        val error = if (value != null) null else translate(Res.string.select_file)
                        ConfirmationState.Item.FileItem(
                            key = item.key,
                            title = item.title,
                            value = value,
                            enabled = item.enabled,
                            error = error,
                            onSelect = {
                                val intent = FilePickerIntent.OpenDocument(
                                    mimeTypes = item.mimeTypes.toTypedArray(),
                                ) { info ->
                                    if (info != null) {
                                        setFile(info.toConfirmationFile())
                                    }
                                }
                                filePickerIntentSink.emit(intent)
                            },
                            onFileDrop = { info ->
                                setFile(info.toConfirmationFile())
                            },
                            onClear = if (value != null && item.enabled) {
                                // lambda
                                {
                                    setFile(null)
                                }
                            } else {
                                null
                            }
                        )
                    }
                }
            }
        }
        .combineToList()
    return itemsFlow
        .map { rawItems ->
            val values = rawItems.associate { it.key to it.value }
            val hiddenKeys = args.hidden?.invoke(values).orEmpty()
            val errors = args.validate?.invoke(values).orEmpty()
                .filterKeys { it !in hiddenKeys }
            val items = rawItems
                .filter { it.key !in hiddenKeys }
                .map { item ->
                    val error = errors[item.key]
                    if (item is ConfirmationState.Item.StringItem && item.valid && error != null) {
                        item.copy(
                            state = item.state.copy(
                                state = item.state.state.copy(error = translate(error)),
                            ),
                        )
                    } else {
                        item
                    }
                }
            val valid = items.all { it.valid } && errors.isEmpty()
            ConfirmationState(
                sideEffects = sideEffects,
                items = Loadable.Ok(items),
                formError = errors.entries.firstOrNull { it.key !in values }?.value?.let { translate(it) },
                onDeny = {
                    resultHandler.complete(ConfirmationResult.Deny) {
                        navigatePopSelf()
                    }
                },
                onConfirm = if (valid) {
                    // lambda
                    {
                        val data = items
                            .associate { it.key to it.value }
                        // The caller owns the confirmed files.
                        items.forEach { item ->
                            val file = (item as? ConfirmationState.Item.FileItem)?.value
                            file?.let { droppedFiles.handOff(it.uri) }
                        }
                        val result = ConfirmationResult.Confirm(data)
                        resultHandler.complete(result) {
                            navigatePopSelf()
                        }
                    }
                } else {
                    null
                },
            )
        }
}

private suspend fun RememberStateFlowScope.confirmationStringItem(
    item: ConfirmationRoute.Args.Item.StringItem,
    cell: TextCell,
    handle: TextFieldHandle,
    initialError: String?,
): ConfirmationState.Item.StringItem {
    val error = initialError ?: confirmationStringItemError(item, cell.text)?.let { translate(it) }
    val sensitive =
        item.type == ConfirmationRoute.Args.Item.StringItem.Type.Password ||
                item.type == ConfirmationRoute.Args.Item.StringItem.Type.Token
    val monospace =
        item.type == ConfirmationRoute.Args.Item.StringItem.Type.Password ||
                item.type == ConfirmationRoute.Args.Item.StringItem.Type.Token ||
                item.type == ConfirmationRoute.Args.Item.StringItem.Type.Regex ||
                item.type == ConfirmationRoute.Args.Item.StringItem.Type.Command
    val password =
        item.type == ConfirmationRoute.Args.Item.StringItem.Type.Password
    val generator = when (item.type) {
        ConfirmationRoute.Args.Item.StringItem.Type.Username -> ConfirmationState.Item.StringItem.Generator.Username
        ConfirmationRoute.Args.Item.StringItem.Type.Password -> ConfirmationState.Item.StringItem.Generator.Password
        ConfirmationRoute.Args.Item.StringItem.Type.Token,
        ConfirmationRoute.Args.Item.StringItem.Type.Text,
        ConfirmationRoute.Args.Item.StringItem.Type.URI,
        ConfirmationRoute.Args.Item.StringItem.Type.Regex,
        ConfirmationRoute.Args.Item.StringItem.Type.Command,
        -> null
    }
    val model = TextFieldModel(
        text = cell.text,
        textRevision = cell.revision,
        hint = item.hint,
        error = error,
        onChange = handle::onChange.takeIf { item.enabled },
        onSetText = handle::setText.takeIf { item.enabled },
    )
    return ConfirmationState.Item.StringItem(
        key = item.key,
        title = item.title,
        description = item.description,
        sensitive = sensitive,
        monospace = monospace,
        password = password,
        generator = generator.takeIf { item.enabled && !item.ephemeral },
        ephemeral = item.ephemeral,
        singleLine = item.singleLine,
        value = cell.text,
        enabled = item.enabled,
        state = model,
    )
}

internal fun confirmationStringItemError(
    item: ConfirmationRoute.Args.Item.StringItem,
    text: String,
): StringResource? = when {
    !item.canBeEmpty && text.isBlank() -> Res.string.error_must_not_be_blank
    item.type == ConfirmationRoute.Args.Item.StringItem.Type.Regex &&
        runCatching { text.toRegex() }.isFailure -> Res.string.error_invalid_regex
    else -> null
}
