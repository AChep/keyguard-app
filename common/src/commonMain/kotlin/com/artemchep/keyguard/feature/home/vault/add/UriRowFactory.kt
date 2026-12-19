package com.artemchep.keyguard.feature.home.vault.add

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.MatchDetection
import com.artemchep.keyguard.common.model.buildDocs
import com.artemchep.keyguard.common.model.titleH
import com.artemchep.keyguard.common.usecase.CipherUnsecureUrlCheck
import com.artemchep.keyguard.common.usecase.GetAutofillDefaultMatchDetection
import com.artemchep.keyguard.core.store.bitwarden.ElementId
import com.artemchep.keyguard.feature.apppicker.AppPickerResult
import com.artemchep.keyguard.feature.apppicker.AppPickerRoute
import com.artemchep.keyguard.feature.auth.common.TextFieldHandle
import com.artemchep.keyguard.feature.auth.common.TextFieldModel
import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.auth.common.util.ValidationUri
import com.artemchep.keyguard.feature.auth.common.util.format
import com.artemchep.keyguard.feature.auth.common.util.validateUri
import com.artemchep.keyguard.feature.confirmation.ConfirmationRoute
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactory
import com.artemchep.keyguard.feature.confirmation.createConfirmationDialogIntent
import com.artemchep.keyguard.feature.editor.BoundRow
import com.artemchep.keyguard.feature.editor.RowFactory
import com.artemchep.keyguard.feature.editor.buildEditorActions
import com.artemchep.keyguard.feature.editor.editAt
import com.artemchep.keyguard.feature.editor.model.EditorItem
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.registerRouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.navigation.state.onClick
import com.artemchep.keyguard.feature.navigation.state.translate
import com.artemchep.keyguard.presentation.editor.EditorAction
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.icons.icon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

class UriRowFactory(
    private val confirmationRouteFactory: ConfirmationRouteFactory,
    private val getAutofillDefaultMatchDetection: GetAutofillDefaultMatchDetection,
    private val cipherUnsecureUrlCheck: CipherUnsecureUrlCheck,
) : RowFactory<EditorItem.Url, DSecret.Uri> {
    override val type: String = "uri"

    override fun RememberStateFlowScope.release(key: String) {
        clearPersistedFlow("$key.uri")
        clearPersistedFlow("$key.match_detection")
    }

    override suspend fun RememberStateFlowScope.bind(
        key: String,
        initial: DSecret.Uri?,
    ): BoundRow<EditorItem.Url, DSecret.Uri> {
        val uriKey = "$key.uri"
        val uriHandle = textFieldHandle(
            key = uriKey,
            initial = initial?.uri.orEmpty(),
        )

        val matchDetectionSink = mutablePersistedFlow("$key.match_detection") {
            MatchDetection.valueOf(initial?.match)
        }

        val picker = appPicker(uriHandle, matchDetectionSink)
        val defaultMatchDetection = getAutofillDefaultMatchDetection()
        val flow = combine(uriHandle.sink, matchDetectionSink, defaultMatchDetection) { cell, match, default ->
            val matchType = match.matchType
            val changeMatch = matchAction(match, matchDetectionSink)
            EditorItem.Url.State(
                options = buildEditorActions {
                    this += changeMatch
                    this += picker
                },
                text = TextFieldModel(
                    id = uriHandle.id,
                    text = cell.text,
                    textRevision = cell.revision,
                    vl = uriWarning(cell.text, matchType ?: default),
                    onChange = uriHandle.editAt(cell.revision),
                    onSetText = uriHandle::setText,
                ),
                matchType = matchType,
                matchTypeTitle = matchType?.let { translate(it.titleH()) },
            )
        }.stateIn(screenScope)
        val item = EditorItem.Url(id = key, state = flow)
        return BoundRow(item) {
            createUriWithPreservedSignatures(uriHandle.sink.value.text, matchDetectionSink.value.matchType, initial)
        }
    }

    private suspend fun RememberStateFlowScope.appPicker(
        handle: TextFieldHandle,
        match: MutableStateFlow<MatchDetection>,
    ) = EditorAction(
        id = "addItem.uri.matchApp",
        icon = EditorActionIcon.Apps,
        title = translate(Res.string.uri_match_app_title),
        indicator = EditorAction.Indicator.Chevron,
        onClick = {
            val route = registerRouteResultReceiver(AppPickerRoute) { result ->
                if (result is AppPickerResult.Confirm) {
                    handle.setText(result.uri)
                    match.value = MatchDetection.Default
                }
            }
            navigate(NavigationIntent.NavigateToRoute(route))
        },
    )

    private suspend fun RememberStateFlowScope.matchAction(
        selected: MatchDetection,
        match: MutableStateFlow<MatchDetection>,
    ) = EditorAction(
        id = "addItem.uri.matchDetection",
        icon = EditorActionIcon.Placeholder,
        title = translate(Res.string.uri_match_detection_title),
        text = translate(selected.matchType.titleH()),
        onClick = onClick {
            val items = MatchDetection.entries.map { type ->
                ConfirmationRoute.Args.Item.EnumItem.Item(
                    key = type.name,
                    title = translate(type.matchType.titleH()),
                )
            }
            val intent = createConfirmationDialogIntent(
                confirmationRouteFactory = confirmationRouteFactory,
                item = ConfirmationRoute.Args.Item.EnumItem(
                    key = "name",
                    value = selected.name,
                    items = items,
                    docs = MatchDetection.buildDocs(translatorScope = this),
                ),
                title = translate(Res.string.uri_match_detection_title),
            ) { match.value = MatchDetection.valueOf(it) }
            navigate(intent)
        },
    )

    private suspend fun RememberStateFlowScope.uriWarning(
        text: String,
        type: DSecret.Uri.MatchType,
    ): TextFieldModel.Vl? {
        if (type == DSecret.Uri.MatchType.RegularExpression) return null
        val result = validateUri(uri = text, allowBlank = true)
        val warning = when {
            result != ValidationUri.OK -> result.format(this)
            cipherUnsecureUrlCheck(text) -> translate(Res.string.uri_unsecure)
            else -> null
        }
        return warning?.let { TextFieldModel.Vl(type = TextFieldModel.Vl.Type.WARNING, text = it) }
    }
}

internal fun createUriWithPreservedSignatures(
    uri: String,
    match: DSecret.Uri.MatchType?,
    initial: DSecret.Uri?,
): DSecret.Uri {
    val signatures = initial
        ?.signatures
        .orEmpty()
        .takeIf { initial?.uri == uri }
        .orEmpty()
    return DSecret.Uri(
        uri = uri,
        match = match,
        signatures = signatures,
        elementId = initial?.elementId ?: ElementId.Empty,
    )
}
