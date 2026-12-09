package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.assertIs

internal const val APP = "com.example.app"
internal const val BROWSER = "com.android.chrome"
internal const val STARTED_AT = 100_000L

internal fun editor(
    packageName: String = APP,
    startedAtMs: Long = STARTED_AT,
    shownAtMs: Long? = null,
    hostViewId: Int? = null,
    fieldKind: FieldKind = FieldKind.Other,
    imeAction: ImeAction = ImeAction.None,
    inputSessionId: Long = 1L,
) = AutofillKeyboardEditor(
    inputSessionId = inputSessionId,
    packageName = packageName,
    startedAtMs = startedAtMs,
    shownAtMs = shownAtMs,
    hostViewId = hostViewId,
    fieldKind = fieldKind,
    imeAction = imeAction,
    noPersonalizedLearning = false,
)

internal fun entry(
    receivedAtMs: Long,
    applicationId: String? = APP,
    webDomain: String? = null,
    hostViewIds: Set<Int> = emptySet(),
    webView: Boolean? = webDomain != null,
) = FillContextEntry(
    applicationId = applicationId,
    webDomain = webDomain,
    webScheme = webDomain?.let { "https" },
    webView = webView,
    hostViewIds = hostViewIds,
    receivedAtMs = receivedAtMs,
)

internal fun context(
    packageName: String = APP,
    webDomain: String? = null,
    source: ContextSource = ContextSource.App,
    isBrowser: Boolean = false,
    // As the fill request of [entry] tells; only those contexts have one.
    webView: Boolean? = when (source) {
        ContextSource.Fresh,
        ContextSource.Sticky,
        -> webDomain != null

        ContextSource.App,
        ContextSource.Manual,
        -> null
    },
) = AutofillKeyboardContext(
    packageName = packageName,
    webDomain = webDomain,
    webScheme = webDomain?.let { "https" },
    webView = webView,
    source = source,
    isBrowser = isBrowser,
)

internal fun ref(id: String) = ItemRef(
    accountId = "account",
    cipherId = id,
)

internal fun builtInField(kind: FieldDescriptorKind) = AutofillKeyboardField(
    ref = FieldRef.BuiltIn(kind),
    kind = kind,
    label = null,
)

/** The fields of a login, as the adapter lists them. */
internal fun loginFields(
    hasUsername: Boolean = true,
    hasPassword: Boolean = true,
    hasTotp: Boolean = false,
): List<AutofillKeyboardField> = buildList {
    if (hasUsername) add(FieldDescriptorKind.Username)
    if (hasPassword) add(FieldDescriptorKind.Password)
    if (hasTotp) {
        add(FieldDescriptorKind.OneTimeCode)
        add(FieldDescriptorKind.OneTimeCodeDigits)
    }
}.map(::builtInField)

internal fun item(
    id: String,
    reprompt: Boolean = false,
    hasUsername: Boolean = true,
    hasPassword: Boolean = true,
    hasTotp: Boolean = false,
    fields: List<AutofillKeyboardField> = loginFields(hasUsername, hasPassword, hasTotp),
) = AutofillKeyboardItem(
    ref = ref(id),
    title = "Title $id",
    subtitle = "user-$id",
    favorite = false,
    reprompt = reprompt,
    fields = fields,
)

internal fun input(
    surface: AutofillKeyboardSurface = AutofillKeyboardSurface.Normal,
    editor: AutofillKeyboardEditor? = editor(),
    context: ContextResolution? = ContextResolution.Resolved(context()),
    vault: VaultInput = VaultInput.Open(items = listOf(item("a")), blocked = false),
    selected: ItemRef? = null,
    pickedItem: AutofillKeyboardItem? = null,
    moveToNextField: Boolean = true,
    switchBack: Boolean = true,
    autofillServiceEnabled: Boolean = true,
    grants: Set<ItemRef> = emptySet(),
    fieldsTarget: FieldsTarget? = null,
) = AutofillKeyboardInput(
    surface = surface,
    editor = editor,
    context = context,
    vault = vault,
    selected = selected,
    pickedItem = pickedItem,
    settings = AutofillKeyboardSettings(
        moveToNextField = moveToNextField,
        switchBack = switchBack,
    ),
    autofillServiceEnabled = autofillServiceEnabled,
    grants = grants,
    fieldsTarget = fieldsTarget,
)

/** The target of the Fields view of the item the [input] selects, as [AutofillKeyboardActions.onFields] makes it. */
internal fun openFieldsTarget(input: AutofillKeyboardInput): FieldsTarget {
    val items = assertIs<AutofillKeyboardState.Items>(buildState(input))
    return FieldsTarget(
        inputSessionId = requireNotNull(input.editor).inputSessionId,
        context = items.context,
        item = items.selected,
    )
}

/** The input with the Fields view open for the item it selects. */
internal fun AutofillKeyboardInput.withFieldsOpen() = copy(fieldsTarget = openFieldsTarget(this))
