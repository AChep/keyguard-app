package com.artemchep.keyguard.feature.autofillkeyboard

/** What the keyboard service does in response to a key. */
sealed interface AutofillKeyboardEffect {
    /**
     * Types a value of the item [ref] into the field of the input session
     * [inputSessionId]. The effects after it run once the field took it.
     */
    sealed interface TypeValue : AutofillKeyboardEffect {
        val ref: ItemRef
        val inputSessionId: Long
    }

    /**
     * Types the value of the item's field [fieldRef], resolved from the
     * vault at this point, if the input session is still [inputSessionId].
     */
    data class TypeField(
        override val ref: ItemRef,
        val fieldRef: FieldRef,
        override val inputSessionId: Long,
    ) : TypeValue

    /**
     * Types the item's one-time code, generated at this point, one digit
     * at a time, starting in the input session [inputSessionId]. Moves to
     * the next field after each digit.
     */
    data class TypeDigits(
        override val ref: ItemRef,
        override val inputSessionId: Long,
    ) : TypeValue

    /**
     * The item [ref] was typed into the field in the [context]. Runs only
     * after its [TypeValue] typed the value. On the item's first fill in
     * the context, the service records the use and may add the context's
     * app or website to the item.
     */
    data class RecordFill(
        val ref: ItemRef,
        val context: AutofillKeyboardContext,
    ) : AutofillKeyboardEffect

    data class PerformEditorAction(
        val action: ImeAction,
    ) : AutofillKeyboardEffect

    /** Switches to the previous keyboard. */
    data object SwitchBack : AutofillKeyboardEffect

    data object ShowInputMethodPicker : AutofillKeyboardEffect

    data object DeleteBackward : AutofillKeyboardEffect

    /** Opens one of Keyguard's screens for the field. */
    sealed interface OpenScreen : AutofillKeyboardEffect {
        /** The context of the field, or null if unknown. */
        val context: AutofillKeyboardContext?
    }

    /**
     * Opens Keyguard's picker for the [context]. The user's pick is kept
     * under the context's key.
     */
    data class OpenPicker(
        override val context: AutofillKeyboardContext,
    ) : OpenScreen

    data class OpenUnlock(
        override val context: AutofillKeyboardContext?,
    ) : OpenScreen

    /** Verifies the user before the re-prompt item [ref] can be filled. */
    data class OpenVerify(
        val ref: ItemRef,
        override val context: AutofillKeyboardContext,
    ) : OpenScreen

    data object Lock : AutofillKeyboardEffect
}

/** The user's item choice, to keep under its context [key]. */
data class AutofillKeyboardSelection(
    val key: ContextKey,
    val ref: ItemRef,
)

/**
 * Turns key taps into effects. Each function takes the current state and
 * returns the effects to run, or none if the key doesn't apply to it.
 * The switch-away panel only offers switching.
 */
object AutofillKeyboardActions {
    fun onFillKey(
        state: AutofillKeyboardState,
        key: FillKey,
        input: AutofillKeyboardInput,
    ): List<AutofillKeyboardEffect> {
        val editor = input.editor
        if (state !is AutofillKeyboardState.Items || editor == null || key !in state.keys) {
            return emptyList()
        }
        val item = state.selectedItem
        return fillEffects(
            item = item,
            context = state.context,
            editor = editor,
            input = input,
            type = AutofillKeyboardEffect.TypeField(
                ref = item.ref,
                fieldRef = FieldRef.BuiltIn(key.fieldKind),
                inputSessionId = editor.inputSessionId,
            ),
            // Stay for the one-time code: the form or the next page
            // may ask for it.
            switchBack = key == FillKey.Password && FillKey.Code !in state.keys,
        )
    }

    fun onSearch(state: AutofillKeyboardState): List<AutofillKeyboardEffect> {
        val effect = when (state) {
            is AutofillKeyboardState.Items -> AutofillKeyboardEffect.OpenPicker(state.context)
            is AutofillKeyboardState.Fields -> AutofillKeyboardEffect.OpenPicker(state.context)
            is AutofillKeyboardState.Empty -> AutofillKeyboardEffect.OpenPicker(state.context)
            // Without a context, there is no key to keep the pick under.
            is AutofillKeyboardState.Locked -> state.context
                ?.let(AutofillKeyboardEffect::OpenPicker)

            // The pick shows in the manual context, see [buildState].
            is AutofillKeyboardState.SiteUnknown -> AutofillKeyboardEffect.OpenPicker(
                context = AutofillKeyboardContext.manual(state.packageName),
            )

            // A blocked context refuses manual picks, as autofill does.
            is AutofillKeyboardState.Blocked,
            is AutofillKeyboardState.Loading,
            is AutofillKeyboardState.SwitchAway,
            -> null
        }
        return listOfNotNull(effect)
    }

    fun onUnlock(state: AutofillKeyboardState): List<AutofillKeyboardEffect> =
        if (state is AutofillKeyboardState.Locked) {
            listOf(AutofillKeyboardEffect.OpenUnlock(state.context))
        } else {
            emptyList()
        }

    fun onLock(state: AutofillKeyboardState): List<AutofillKeyboardEffect> = when (state) {
        is AutofillKeyboardState.SwitchAway,
        is AutofillKeyboardState.Locked,
        -> emptyList()

        else -> listOf(AutofillKeyboardEffect.Lock)
    }

    fun onSwitch(): List<AutofillKeyboardEffect> =
        listOf(AutofillKeyboardEffect.SwitchBack)

    fun onSwitchLongPress(): List<AutofillKeyboardEffect> =
        listOf(AutofillKeyboardEffect.ShowInputMethodPicker)

    fun onBackspace(state: AutofillKeyboardState): List<AutofillKeyboardEffect> =
        if (state is AutofillKeyboardState.SwitchAway) {
            emptyList()
        } else {
            listOf(AutofillKeyboardEffect.DeleteBackward)
        }

    /** The user tapped the action key, so the field's action runs whatever it is. */
    fun onAction(state: AutofillKeyboardState): List<AutofillKeyboardEffect> =
        if (state is AutofillKeyboardState.SwitchAway || state.imeAction == ImeAction.None) {
            emptyList()
        } else {
            listOf(AutofillKeyboardEffect.PerformEditorAction(state.imeAction))
        }

    /** Returns the selection to keep, or null if [ref] is not one of the items. */
    fun onSelect(
        state: AutofillKeyboardState,
        ref: ItemRef,
    ): AutofillKeyboardSelection? {
        val items = state as? AutofillKeyboardState.Items
        return if (items != null && items.items.any { it.ref == ref }) {
            AutofillKeyboardSelection(
                key = items.context.key,
                ref = ref,
            )
        } else {
            null
        }
    }
}

/**
 * Types the [field] of the item of the Fields view. Moves to the next
 * field as a fill key does, but never switches back: the user may want
 * another field. The adapter closes the view when the effects type
 * something.
 */
fun AutofillKeyboardActions.onField(
    state: AutofillKeyboardState,
    field: FieldRef,
    input: AutofillKeyboardInput,
): List<AutofillKeyboardEffect> {
    val fields = state as? AutofillKeyboardState.Fields
    val editor = input.editor
    val descriptor = fields?.item?.fields?.firstOrNull { it.ref == field }
    if (fields == null || editor == null || descriptor == null) {
        return emptyList()
    }
    val type = if (descriptor.kind == FieldDescriptorKind.OneTimeCodeDigits) {
        AutofillKeyboardEffect.TypeDigits(
            ref = fields.item.ref,
            inputSessionId = editor.inputSessionId,
        )
    } else {
        AutofillKeyboardEffect.TypeField(
            ref = fields.item.ref,
            fieldRef = field,
            inputSessionId = editor.inputSessionId,
        )
    }
    return fillEffects(
        item = fields.item,
        context = fields.context,
        editor = editor,
        input = input,
        type = type,
    )
}

/**
 * The effects of a fill of the [item]: the [type] effect, the record of
 * the use, the NEXT action, and the switch back if [switchBack] and the
 * setting allow it. A re-prompt item the user hasn't verified opens the
 * verification instead.
 *
 * Never runs GO, DONE or SEND: those may submit a form the user hasn't
 * checked.
 */
private fun fillEffects(
    item: AutofillKeyboardItem,
    context: AutofillKeyboardContext,
    editor: AutofillKeyboardEditor,
    input: AutofillKeyboardInput,
    type: AutofillKeyboardEffect.TypeValue,
    switchBack: Boolean = false,
): List<AutofillKeyboardEffect> {
    if (item.reprompt && item.ref !in input.grants) {
        return listOf(
            AutofillKeyboardEffect.OpenVerify(
                ref = item.ref,
                context = context,
            ),
        )
    }
    // The field asks not to learn from what it is given, so
    // neither does the vault.
    val record = AutofillKeyboardEffect.RecordFill(
        ref = item.ref,
        context = context,
    ).takeUnless { editor.noPersonalizedLearning }
    // The code digit by digit moves through the fields itself.
    val next = AutofillKeyboardEffect.PerformEditorAction(ImeAction.Next)
        .takeIf {
            type !is AutofillKeyboardEffect.TypeDigits &&
                input.settings.moveToNextField &&
                editor.imeAction == ImeAction.Next
        }
    val back = AutofillKeyboardEffect.SwitchBack
        .takeIf { switchBack && input.settings.switchBack }
    return listOfNotNull(type, record, next, back)
}
