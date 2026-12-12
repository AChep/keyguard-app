package com.artemchep.keyguard.android.autofillkeyboard

import android.os.Build
import android.os.SystemClock
import com.artemchep.keyguard.android.autofill.AUTOFILL_VAULT_KEEP_IN_MEMORY_MS
import com.artemchep.keyguard.android.autofill.AutofillFillContext
import com.artemchep.keyguard.android.autofill.AutofillFillContextStore
import com.artemchep.keyguard.android.autofill.AutofillUrlBlockCheck
import com.artemchep.keyguard.android.autofill.AutofillVault
import com.artemchep.keyguard.android.autofill.autofillTargetOf
import com.artemchep.keyguard.android.autofill.sharedAutofillVaultFlow
import com.artemchep.keyguard.common.model.AutofillFormKind
import com.artemchep.keyguard.common.model.AutofillHint
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.GetAppIcons
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardMoveToNextField
import com.artemchep.keyguard.common.usecase.GetAutofillKeyboardSwitchBack
import com.artemchep.keyguard.common.usecase.GetTotpCode
import com.artemchep.keyguard.common.usecase.GetVaultSession
import com.artemchep.keyguard.common.usecase.GetWebsiteIcons
import com.artemchep.keyguard.common.usecase.blocksFill
import com.artemchep.keyguard.common.util.isBrowserForSuggestions
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardActions
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardContext
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEditor
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardEffect
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardInput
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardSettings
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardState
import com.artemchep.keyguard.feature.autofillkeyboard.AutofillKeyboardSurface
import com.artemchep.keyguard.feature.autofillkeyboard.CarriedContexts
import com.artemchep.keyguard.feature.autofillkeyboard.ContextKey
import com.artemchep.keyguard.feature.autofillkeyboard.ContextResolution
import com.artemchep.keyguard.feature.autofillkeyboard.FieldRef
import com.artemchep.keyguard.feature.autofillkeyboard.FieldsTarget
import com.artemchep.keyguard.feature.autofillkeyboard.FillContextEntry
import com.artemchep.keyguard.feature.autofillkeyboard.FillKey
import com.artemchep.keyguard.feature.autofillkeyboard.ItemRef
import com.artemchep.keyguard.feature.autofillkeyboard.VaultInput
import com.artemchep.keyguard.feature.autofillkeyboard.afterResolved
import com.artemchep.keyguard.feature.autofillkeyboard.afterScreenOpened
import com.artemchep.keyguard.feature.autofillkeyboard.afterWindowHidden
import com.artemchep.keyguard.feature.autofillkeyboard.buildState
import com.artemchep.keyguard.feature.autofillkeyboard.onField
import com.artemchep.keyguard.feature.autofillkeyboard.onFields
import com.artemchep.keyguard.feature.autofillkeyboard.onFieldsBack
import com.artemchep.keyguard.feature.autofillkeyboard.resolveContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * Items match by app and website alone, in the same order for every
 * field, in the keyboard and in Keyguard's picker for it.
 */
internal val AUTOFILL_KEYBOARD_MATCH_HINTS = listOf(
    AutofillHint.USERNAME,
    AutofillHint.PASSWORD,
)

/** A key of the panel. The controller turns its tap into the effects of the pure actions. */
internal sealed interface AutofillKeyboardKey {
    /** An item of the strip. */
    data class Select(
        val ref: ItemRef,
    ) : AutofillKeyboardKey

    /** A fill key of the selected item. */
    data class Fill(
        val fillKey: FillKey,
    ) : AutofillKeyboardKey

    /** A field of the Fields view. */
    data class Field(
        val ref: FieldRef,
    ) : AutofillKeyboardKey

    /** Opens the Fields view of the selected item. */
    data object Fields : AutofillKeyboardKey

    /** Closes the Fields view. */
    data object FieldsBack : AutofillKeyboardKey

    data object Search : AutofillKeyboardKey

    data object Unlock : AutofillKeyboardKey

    data object Lock : AutofillKeyboardKey

    data object Switch : AutofillKeyboardKey

    data object SwitchLongPress : AutofillKeyboardKey

    data object Backspace : AutofillKeyboardKey

    data object Action : AutofillKeyboardKey
}

/**
 * The panel's state, the input it was built from, and how its items
 * look. The visuals are not part of the pure state.
 */
internal data class AutofillKeyboardSnapshot(
    val input: AutofillKeyboardInput,
    val state: AutofillKeyboardState,
    val visuals: Map<ItemRef, AutofillKeyboardItemVisuals> = emptyMap(),
    /**
     * What the Fields view shows next to each field: plain values, and
     * secrets masked. Empty unless the view is open.
     */
    val fieldPreviews: Map<FieldRef, String> = emptyMap(),
)

/** The field the keyboard types into, and where it is. */
private data class EditorInput(
    val editor: AutofillKeyboardEditor?,
    val surface: AutofillKeyboardSurface,
)

/** Everything the context of an editor is resolved from. */
private data class ContextInput(
    val editor: EditorInput,
    val entries: List<FillContextEntry>,
    val windowShownAtMs: Long?,
    val carried: CarriedContexts,
)

/** The [editor] with its context, resolved together so they never mismatch. */
private data class EditorContext(
    val editor: EditorInput,
    val resolution: ContextResolution?,
)

/**
 * The vault in one context: the pure input, and the matched items
 * themselves, which never leave the controller.
 */
private class VaultMatch(
    val input: VaultInput,
    val secrets: Map<ItemRef, DSecret> = emptyMap(),
    /** How the [secrets] look. */
    val visuals: Map<ItemRef, AutofillKeyboardItemVisuals> = emptyMap(),
    /**
     * The items of the vault by their refs, to find the item the user
     * picked in Keyguard in, or null if the context takes no picks.
     */
    private val pickable: Lazy<Map<ItemRef, DSecret>>? = null,
) {
    /** The item [ref] of the vault, if the context takes picks and the vault has it. */
    fun pickedSecretOrNull(ref: ItemRef): DSecret? = pickable?.value?.get(ref)
}

/** The [context] with the vault matched in it, computed together so they never mismatch. */
private class MatchInput(
    val context: EditorContext,
    val vault: AutofillVault?,
    val iconSettings: AutofillKeyboardIconSettings,
    val windowShownAtMs: Long,
)

private class MatchedContext(
    val context: EditorContext,
    val match: VaultMatch,
    /** The icon settings the [match] was made with. */
    val iconSettings: AutofillKeyboardIconSettings,
)

/**
 * What a match of items depends on. The vault compares by identity: a
 * new one has new items.
 */
private data class ItemsMatchKey(
    val vault: AutofillVault.Open,
    val applicationId: String,
    val formKind: AutofillFormKind,
    val webDomain: String?,
    val webScheme: String?,
    val iconSettings: AutofillKeyboardIconSettings,
    /**
     * Matches again every time the panel shows, so that a new blocked
     * URI or match setting applies; input restarts reuse the match.
     */
    val windowShownAtMs: Long,
)

/**
 * Builds the keyboard's state from the editor, the fill requests autofill
 * saw, the vault and the settings, and turns key taps into [effects]. The
 * service owns it and runs the effects.
 */
internal class AutofillKeyboardController(
    scope: CoroutineScope,
    private val fillContextStore: AutofillFillContextStore,
    private val carriedContextStore: AutofillKeyboardCarriedContextStore,
    /** The picks and grants of the open vault, or null while it is locked. */
    selectionStores: Flow<AutofillKeyboardSelectionStore?>,
    getVaultSession: GetVaultSession,
    getMoveToNextField: GetAutofillKeyboardMoveToNextField,
    getSwitchBack: GetAutofillKeyboardSwitchBack,
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
    private val getTotpCode: GetTotpCode,
    private val urlBlockCheck: AutofillUrlBlockCheck,
    private val isAutofillServiceEnabled: () -> Boolean,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val editorSink = MutableStateFlow(
        EditorInput(
            editor = null,
            surface = AutofillKeyboardSurface.Normal,
        ),
    )

    /** When the keyboard window was shown, or null while it is hidden. */
    private val windowShownAtSink = MutableStateFlow<Long?>(null)

    /**
     * What the user opened the Fields view for, or null if it's closed.
     * The view closes when the target of the panel's input changes.
     */
    private val fieldsTargetSink = MutableStateFlow<FieldsTarget?>(null)

    /** Each element is the effects of one key tap, to run in order. */
    private val effectSink = Channel<List<AutofillKeyboardEffect>>(Channel.UNLIMITED)

    val effects: Flow<List<AutofillKeyboardEffect>> = effectSink.receiveAsFlow()

    val surface: AutofillKeyboardSurface
        get() = editorSink.value.surface

    private val vaultFlow: Flow<AutofillVault> = getVaultSession
        .sharedAutofillVaultFlow(scope)

    private val selectionStoreState: StateFlow<AutofillKeyboardSelectionStore?> = selectionStores
        .stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = null,
        )

    /** The picks and grants of the open vault, or null while it is locked. */
    val selectionStore: AutofillKeyboardSelectionStore?
        get() = selectionStoreState.value

    /** The entries of the selection store, for the panel. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val selectionEntriesFlow: Flow<AutofillKeyboardSelectionStore.Entries> = selectionStoreState
        .flatMapLatest { store -> store?.entries ?: flowOf(AutofillKeyboardSelectionStore.Entries()) }
        .shareIn(
            scope = scope,
            // Never replay the entries of before the panel hid: the
            // store emits its live ones right away.
            started = SharingStarted.WhileSubscribed(replayExpirationMillis = 0L),
            replay = 1,
        )

    val snapshot: StateFlow<AutofillKeyboardSnapshot> = combine(
        matchedContextFlow(iconSettingsFlowOf(getAppIcons, getWebsiteIcons)),
        settingsFlowOf(getMoveToNextField, getSwitchBack),
        autofillServiceEnabledFlow(),
        selectionEntriesFlow
            // Only the picks and the grants show.
            .map { entries -> entries.copy(filled = emptyMap()) }
            .distinctUntilChanged(),
        fieldsTargetSink,
    ) { matched, settings, autofillServiceEnabled, selections, openFieldsTarget ->
        val context = matched.context
        val key = selectionKeyOf(context)
        val selected = key?.let(selections::selection)?.ref
        // A pick from Keyguard's search may be an item that doesn't
        // match the context, e.g. for a website it has no link to.
        val pickedSecret = selected
            ?.takeUnless { it in matched.match.secrets }
            ?.let(matched.match::pickedSecretOrNull)
        val input = AutofillKeyboardInput(
            surface = context.editor.surface,
            editor = context.editor.editor,
            context = context.resolution,
            vault = matched.match.input,
            selected = selected,
            pickedItem = pickedSecret?.toAutofillKeyboardItem(),
            settings = settings,
            autofillServiceEnabled = autofillServiceEnabled,
            grants = key?.let(selections::grants).orEmpty(),
            fieldsTarget = openFieldsTarget,
        )
        val state = buildState(input)
        if (openFieldsTarget != null && state !is AutofillKeyboardState.Fields) {
            // The editor, the context or the selected item changed.
            fieldsTargetSink.compareAndSet(openFieldsTarget, null)
        }
        val fieldPreviews = (state as? AutofillKeyboardState.Fields)
            ?.let { fields ->
                val ref = fields.item.ref
                val secret = matched.match.secrets[ref]
                    ?: pickedSecret?.takeIf { it.itemRef == ref }
                secret?.autofillKeyboardFieldPreviews(fields.item.fields)
            }
            .orEmpty()
        val visuals = if (pickedSecret != null) {
            val pickedVisuals = pickedSecret.toAutofillKeyboardItemVisuals(matched.iconSettings)
            matched.match.visuals + (pickedSecret.itemRef to pickedVisuals)
        } else {
            matched.match.visuals
        }
        AutofillKeyboardSnapshot(
            input = input,
            state = state,
            visuals = visuals,
            fieldPreviews = fieldPreviews,
        )
    }
        // Finding the picked item reads through the whole vault.
        .flowOn(Dispatchers.Default)
        .stateIn(
            scope = scope,
            // Keeps the context in memory as long as the vault.
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = AUTOFILL_VAULT_KEEP_IN_MEMORY_MS,
                // Never show a stale panel of the previous field.
                replayExpirationMillis = 0L,
            ),
            initialValue = snapshotOf(initialInput),
        )

    /**
     * The input started. The [editor] is null if the field can't take
     * text.
     */
    fun onEditorStarted(
        editor: AutofillKeyboardEditor?,
        surface: AutofillKeyboardSurface,
    ) {
        editorSink.value = EditorInput(
            editor = editor,
            surface = surface,
        )
    }

    /**
     * The panel was shown for the current input. A browser asks autofill
     * at this point, which may be long after the input of a field that the
     * page focused on load started.
     */
    fun onEditorShown(nowMs: Long) {
        editorSink.update { input ->
            input.copy(editor = input.editor?.copy(shownAtMs = nowMs))
        }
    }

    fun onFinishInput() {
        editorSink.value = editorSink.value.copy(editor = null)
    }

    /**
     * The window showed. An input restart shows it again without hiding
     * it first; that keeps the time it was first shown, and so the sticky
     * context.
     */
    fun onWindowShown() {
        if (windowShownAtSink.value == null) {
            windowShownAtSink.value = now()
        }
    }

    fun onWindowHidden() {
        windowShownAtSink.value = null
        carriedContextStore.update { afterWindowHidden() }
    }

    /**
     * The keyboard opens Keyguard's activity for the current field in the
     * [context]. That hides the keyboard window, which ends the sticky
     * context, and a browser may send no fill request when the user comes
     * back to the field. Keeps the context for that field until then.
     */
    fun onActivityOpened(context: AutofillKeyboardContext?) {
        val editor = editorSink.value.editor
        carriedContextStore.update { afterScreenOpened(context, editor) }
    }

    /**
     * The user tapped the [key]. Turns it into the effects of the pure
     * actions, for the state at the time of the tap.
     */
    fun onKey(key: AutofillKeyboardKey) {
        val (input, state) = snapshot.value
        when (key) {
            is AutofillKeyboardKey.Select -> AutofillKeyboardActions.onSelect(state, key.ref)
                ?.let { selection -> selectionStore?.select(selection.key, selection.ref) }

            AutofillKeyboardKey.Fields -> AutofillKeyboardActions.onFields(state, input)
                ?.let { target -> fieldsTargetSink.value = target }

            AutofillKeyboardKey.FieldsBack -> if (AutofillKeyboardActions.onFieldsBack(state)) {
                fieldsTargetSink.value = null
            }

            else -> {
                val effects = effectsOf(key, state, input)
                // Back to the items once the field is typed.
                if (key is AutofillKeyboardKey.Field && effects.any { it is AutofillKeyboardEffect.TypeValue }) {
                    fieldsTargetSink.value = null
                }
                if (effects.isNotEmpty()) {
                    effectSink.trySend(effects)
                }
            }
        }
    }

    /**
     * The value of the [field] of the item [ref], read from the live vault
     * now, or null if the vault is locked or the item has no such value.
     */
    suspend fun loadFieldValue(
        ref: ItemRef,
        field: FieldRef,
    ): String? = withContext(Dispatchers.Default) {
        val vault = vaultFlow.first() as? AutofillVault.Open
        vault?.getCiphers()
            ?.first()
            ?.firstOrNull { it.itemRef == ref }
            ?.autofillKeyboardFieldValue(field, getTotpCode)
    }

    /**
     * Resolves the context of every editor, again when a browser stops
     * waiting for its fill request and when a fill request arrives.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun contextFlow(): Flow<EditorContext> {
        val entriesFlow = fillContextStore.contexts
            .map { contexts -> contexts.map(::fillContextEntryOf) }
        return combine(
            editorSink,
            entriesFlow,
            windowShownAtSink,
            carriedContextStore.contexts,
            ::ContextInput,
        ).transformLatest { contextInput ->
            val input = contextInput.editor
            val windowShownAtMs = contextInput.windowShownAtMs
            val editor = input.editor
            if (editor == null || input.surface != AutofillKeyboardSurface.Normal) {
                emit(EditorContext(input, resolution = null))
                return@transformLatest
            }
            val isBrowser = isBrowserForSuggestions(editor.packageName)
            while (true) {
                val nowMs = now()
                val resolution = resolveContext(
                    editor = editor,
                    entries = contextInput.entries,
                    isBrowser = isBrowser,
                    nowMs = nowMs,
                    carried = contextInput.carried,
                    windowShownAtMs = windowShownAtMs,
                )
                emit(EditorContext(input, resolution))
                // After the emit, as a change restarts this block. It
                // resolves the same context again, which changes nothing.
                carriedContextStore.update { afterResolved(resolution, editor, windowShownAtMs) }

                val untilMs = (resolution as? ContextResolution.Pending)?.untilMs
                    ?: break
                delay((untilMs - nowMs).coerceAtLeast(1L))
            }
        }
    }

    /**
     * Matches the vault in the context of every editor. Until the match
     * of a new context is ready, the previous context and its match stay.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun matchedContextFlow(
        iconSettingsFlow: Flow<AutofillKeyboardIconSettings>,
    ): Flow<MatchedContext> = flow {
        // One per collection: it remembers items of the vault, which
        // must not stay in memory once the panel is gone.
        val matcher = AutofillKeyboardMatcher(urlBlockCheck)
        val matches = combine(
            // A fill request of another app resolves to the same context.
            contextFlow().distinctUntilChanged(),
            vaultFlow
                .map<AutofillVault, AutofillVault?> { it }
                .onStart { emit(null) },
            iconSettingsFlow,
            // Hiding the panel keeps the last match.
            windowShownAtSink.filterNotNull(),
        ) { context, vault, iconSettings, windowShownAtMs ->
            MatchInput(context, vault, iconSettings, windowShownAtMs)
        }.mapLatest { input ->
            MatchedContext(
                context = input.context,
                match = matcher.match(
                    vault = input.vault,
                    resolution = input.context.resolution,
                    iconSettings = input.iconSettings,
                    windowShownAtMs = input.windowShownAtMs,
                ),
                iconSettings = input.iconSettings,
            )
        }
        emitAll(matches)
    }
        .flowOn(Dispatchers.Default)

    /**
     * Checked every time the window shows: the user may turn it on in
     * between. Not when it hides, which needs no new value.
     */
    private fun autofillServiceEnabledFlow(): Flow<Boolean> = windowShownAtSink
        .filterNotNull()
        .map { isAutofillServiceEnabled() }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)
}

/**
 * Matches the items of the vault in a context, with the rules of autofill.
 * Remembers the last match of items and reuses it while its vault, target
 * and icon settings stay: an input restart or the panel showing resolves
 * the same target again.
 */
private class AutofillKeyboardMatcher(
    private val urlBlockCheck: AutofillUrlBlockCheck,
) {
    private var lastMatch: Pair<ItemsMatchKey, VaultMatch>? = null

    /** The items of the last vault by their refs, built on first use. */
    private var lastPickable: Pair<AutofillVault.Open, Lazy<Map<ItemRef, DSecret>>>? = null

    /** The vault in the [resolution]'s context, or loading while the [vault] is unknown. */
    suspend fun match(
        vault: AutofillVault?,
        resolution: ContextResolution?,
        iconSettings: AutofillKeyboardIconSettings,
        windowShownAtMs: Long,
    ): VaultMatch {
        // Keeps no items of another vault, such as one that locked.
        if (lastMatch?.first?.vault !== vault) {
            lastMatch = null
        }
        if (lastPickable?.first !== vault) {
            lastPickable = null
        }
        return when (vault) {
            null -> VaultMatch(VaultInput.Loading)
            is AutofillVault.Locked -> VaultMatch(VaultInput.Locked)
            is AutofillVault.Open -> {
                when (resolution) {
                    is ContextResolution.Resolved -> matchOrNothing(
                        vault = vault,
                        context = resolution.context,
                        iconSettings = iconSettings,
                        windowShownAtMs = windowShownAtMs,
                    )
                    // An unknown site matches nothing, but takes picks from
                    // Keyguard.
                    ContextResolution.SiteUnknown -> VaultMatch(
                        input = VaultInput.Open(items = emptyList(), blocked = false),
                        pickable = pickableOf(vault),
                    )

                    // The panel shows no items, so there is nothing to match.
                    is ContextResolution.Pending,
                    null,
                    -> VaultMatch(VaultInput.Open(items = emptyList(), blocked = false))
                }
            }
        }
    }

    /** Shows no items if matching fails, rather than taking the keyboard down. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun matchOrNothing(
        vault: AutofillVault.Open,
        context: AutofillKeyboardContext,
        iconSettings: AutofillKeyboardIconSettings,
        windowShownAtMs: Long,
    ): VaultMatch {
        val key = ItemsMatchKey(
            vault = vault,
            // Keep the package even when it is only used for block checks.
            applicationId = context.packageName,
            formKind = context.formKind,
            webDomain = context.webDomain,
            webScheme = context.webScheme,
            iconSettings = iconSettings,
            windowShownAtMs = windowShownAtMs,
        )
        lastMatch
            ?.takeIf { (lastKey, _) -> lastKey == key }
            ?.let { (_, match) -> return match }
        return try {
            matchItems(key)
                .also { match -> lastMatch = key to match }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            VaultMatch(VaultInput.Open(items = emptyList(), blocked = false))
        }
    }

    /** The items that match the target of the [key], unless it is blocked for autofill. */
    private suspend fun matchItems(
        key: ItemsMatchKey,
    ): VaultMatch {
        val vault = key.vault
        val target = autofillTargetOf(
            applicationId = key.applicationId,
            formKind = key.formKind,
            webDomain = key.webDomain,
            webScheme = key.webScheme,
            hints = AUTOFILL_KEYBOARD_MATCH_HINTS,
        )
        val blocked = urlBlockCheck
            .matching(target, vault.urlBlocks)
            .any { it.blocksFill }
        if (blocked) {
            // Takes no picks from Keyguard either, as autofill does.
            return VaultMatch(VaultInput.Open(items = emptyList(), blocked = true))
        }
        val secrets = vault.suggestions(target)
        return VaultMatch(
            input = VaultInput.Open(
                items = secrets.map { it.toAutofillKeyboardItem() },
                blocked = false,
            ),
            secrets = secrets.associateBy { it.itemRef },
            visuals = secrets.associate { secret ->
                secret.itemRef to secret.toAutofillKeyboardItemVisuals(key.iconSettings)
            },
            pickable = pickableOf(vault),
        )
    }

    /** The items of the [vault] by their refs, built once per vault, on first use. */
    private fun pickableOf(vault: AutofillVault.Open): Lazy<Map<ItemRef, DSecret>> =
        lastPickable?.second
            ?: lazy { vault.ciphers.associateBy { it.itemRef } }
                .also { pickable -> lastPickable = vault to pickable }
}

private fun settingsFlowOf(
    getMoveToNextField: GetAutofillKeyboardMoveToNextField,
    getSwitchBack: GetAutofillKeyboardSwitchBack,
): Flow<AutofillKeyboardSettings> = combine(
    getMoveToNextField(),
    getSwitchBack(),
) { moveToNextField, switchBack ->
    AutofillKeyboardSettings(
        moveToNextField = moveToNextField,
        switchBack = switchBack,
    )
}

private fun iconSettingsFlowOf(
    getAppIcons: GetAppIcons,
    getWebsiteIcons: GetWebsiteIcons,
): Flow<AutofillKeyboardIconSettings> = combine(
    getAppIcons(),
    getWebsiteIcons(),
) { appIcons, websiteIcons ->
    AutofillKeyboardIconSettings(
        appIcons = appIcons,
        websiteIcons = websiteIcons,
    )
}

/**
 * The effects of the tap of the [key] in the [state]. The keys that
 * change the panel instead have none, see [AutofillKeyboardController.onKey].
 */
private fun effectsOf(
    key: AutofillKeyboardKey,
    state: AutofillKeyboardState,
    input: AutofillKeyboardInput,
): List<AutofillKeyboardEffect> = when (key) {
    is AutofillKeyboardKey.Fill -> AutofillKeyboardActions.onFillKey(state, key.fillKey, input)
    is AutofillKeyboardKey.Field -> AutofillKeyboardActions.onField(state, key.ref, input)
    AutofillKeyboardKey.Search -> AutofillKeyboardActions.onSearch(state)
    AutofillKeyboardKey.Unlock -> AutofillKeyboardActions.onUnlock(state)
    AutofillKeyboardKey.Lock -> AutofillKeyboardActions.onLock(state)
    AutofillKeyboardKey.Switch -> AutofillKeyboardActions.onSwitch()
    AutofillKeyboardKey.SwitchLongPress -> AutofillKeyboardActions.onSwitchLongPress()
    AutofillKeyboardKey.Backspace -> AutofillKeyboardActions.onBackspace(state)
    AutofillKeyboardKey.Action -> AutofillKeyboardActions.onAction(state)
    is AutofillKeyboardKey.Select,
    AutofillKeyboardKey.Fields,
    AutofillKeyboardKey.FieldsBack,
    -> emptyList()
}

private val initialInput = AutofillKeyboardInput(
    surface = AutofillKeyboardSurface.Normal,
    editor = null,
    context = null,
    vault = VaultInput.Loading,
    selected = null,
    pickedItem = null,
    settings = AutofillKeyboardSettings(
        moveToNextField = true,
        switchBack = true,
    ),
    autofillServiceEnabled = false,
    grants = emptySet(),
)

/**
 * The key of the user's pick and grants for the [context]: its own, or
 * that of the manual context while the browser's website is unknown.
 */
private fun selectionKeyOf(context: EditorContext): ContextKey? = when (val resolution = context.resolution) {
    is ContextResolution.Resolved -> resolution.context.key
    ContextResolution.SiteUnknown -> context.editor.editor
        ?.packageName
        ?.let { AutofillKeyboardContext.manual(it).key }

    is ContextResolution.Pending,
    null,
    -> null
}

private fun snapshotOf(input: AutofillKeyboardInput) = AutofillKeyboardSnapshot(
    input = input,
    state = buildState(input),
)

internal val AutofillKeyboardContext.formKind: AutofillFormKind
    get() = when {
        isWebForm || webDomain != null || webScheme != null || webView == true -> AutofillFormKind.Web
        isNativeBrowserForm -> AutofillFormKind.Native
        else -> AutofillFormKind.Unknown
    }

internal fun fillContextEntryOf(context: AutofillFillContext) = FillContextEntry(
    applicationId = context.applicationId,
    webDomain = context.webDomain,
    webScheme = context.webScheme,
    webView = context.webView,
    hostViewIds = hostViewIdsOf(context),
    receivedAtMs = context.receivedAtElapsedMs,
    isNativeForm = context.formKind == AutofillFormKind.Native,
    isWebForm = context.formKind == AutofillFormKind.Web,
)

/** The view ids of the request's fields, on Android 16 and newer. */
private fun hostViewIdsOf(context: AutofillFillContext): Set<Int> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        buildSet {
            // Native evidence belongs to the parsed fields only.
            if (context.formKind != AutofillFormKind.Native || !isBrowserForSuggestions(context.applicationId)) {
                context.focusedId?.let { add(it.viewId) }
            }
            context.fieldIds.forEach { add(it.viewId) }
        }
    } else {
        emptySet()
    }
