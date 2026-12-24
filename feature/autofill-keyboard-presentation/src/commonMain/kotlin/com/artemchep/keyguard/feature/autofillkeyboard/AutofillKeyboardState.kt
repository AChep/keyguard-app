package com.artemchep.keyguard.feature.autofillkeyboard

/** Where the focused field is, as the adapter sees it. */
enum class AutofillKeyboardSurface {
    Normal,

    /** One of Keyguard's own fields, such as the master password. */
    OwnApp,

    /** The device lock screen. */
    DeviceLocked,
}

data class AutofillKeyboardSettings(
    /** Run the field's NEXT action after a fill. */
    val moveToNextField: Boolean,
    /** Switch back to the previous keyboard after the password is filled. */
    val switchBack: Boolean,
)

/** One snapshot of everything the keyboard's state depends on. */
data class AutofillKeyboardInput(
    val surface: AutofillKeyboardSurface,
    val editor: AutofillKeyboardEditor?,
    /** The context of the [editor], or null while there is no editor. */
    val context: ContextResolution?,
    val vault: VaultInput,
    /** The item the user picked in this context, if any. */
    val selected: ItemRef?,
    /**
     * The [selected] item, if the user picked it in Keyguard and it is not
     * one of the matched items, e.g. for a website it has no link to.
     */
    val pickedItem: AutofillKeyboardItem?,
    val settings: AutofillKeyboardSettings,
    val autofillServiceEnabled: Boolean,
    /** The re-prompt items the user verified in this context. */
    val grants: Set<ItemRef>,
    /**
     * What the user opened the Fields view for, see
     * [AutofillKeyboardActions.onFields]. The view shows while it is the
     * target of this input: the same editor, context and selected item.
     */
    val fieldsTarget: FieldsTarget? = null,
)

/** The keys that type a value of the selected item. */
enum class FillKey {
    Username,
    Password,
    Code,
}

/** The keyboard's panel. Never holds a value of an item. */
sealed interface AutofillKeyboardState {
    /** The action of the field, for the action key. */
    val imeAction: ImeAction

    /** The panel can't help here. Shows no vault data. */
    data class SwitchAway(
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    /** The vault or the context is still loading. */
    data class Loading(
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    data class Locked(
        val context: AutofillKeyboardContext?,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    /** The context is blocked for autofill, so manual picks are refused too. */
    data class Blocked(
        val context: AutofillKeyboardContext,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    /** A browser field whose website is unknown. */
    data class SiteUnknown(
        /** The browser's package. */
        val packageName: String,
        val autofillServiceEnabled: Boolean,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    /** No item matches the context. */
    data class Empty(
        val context: AutofillKeyboardContext,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState

    data class Items(
        val context: AutofillKeyboardContext,
        val items: List<AutofillKeyboardItem>,
        val selected: ItemRef,
        /** The fill keys of the selected item. */
        val keys: List<FillKey>,
        /** The key that fits the field, if the selected item has it. */
        val suggested: FillKey?,
        /** The Fields key shows: the selected item has fields that the fill keys don't type. */
        val fieldsKey: Boolean,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState {
        init {
            require(items.any { it.ref == selected }) {
                "The selected item must be one of the items."
            }
        }

        val selectedItem: AutofillKeyboardItem
            get() = items.first { it.ref == selected }
    }

    /** The fields of the selected [item], to type one at a time. */
    data class Fields(
        val context: AutofillKeyboardContext,
        val item: AutofillKeyboardItem,
        override val imeAction: ImeAction,
    ) : AutofillKeyboardState
}

/** Builds the panel's state from the [input]. */
fun buildState(input: AutofillKeyboardInput): AutofillKeyboardState {
    val imeAction = input.editor?.imeAction ?: ImeAction.None
    if (input.surface != AutofillKeyboardSurface.Normal) {
        return AutofillKeyboardState.SwitchAway(imeAction)
    }
    return when (val vault = input.vault) {
        VaultInput.Loading -> AutofillKeyboardState.Loading(imeAction)
        VaultInput.Locked -> AutofillKeyboardState.Locked(
            context = (input.context as? ContextResolution.Resolved)?.context,
            imeAction = imeAction,
        )

        is VaultInput.Open -> buildOpenState(input, vault, imeAction)
    }
}

private fun buildOpenState(
    input: AutofillKeyboardInput,
    vault: VaultInput.Open,
    imeAction: ImeAction,
): AutofillKeyboardState = when (val resolution = input.context) {
    null,
    is ContextResolution.Pending,
    -> AutofillKeyboardState.Loading(imeAction)

    ContextResolution.SiteUnknown -> buildSiteUnknownState(input, imeAction)

    is ContextResolution.Resolved -> {
        val context = resolution.context
        val items = (listOfNotNull(input.pickedItem) + vault.items)
            .distinctBy { it.ref }
        when {
            // Refuses the item picked in Keyguard too, as autofill does.
            vault.blocked -> AutofillKeyboardState.Blocked(context, imeAction)
            items.isEmpty() -> AutofillKeyboardState.Empty(context, imeAction)
            else -> buildItemsState(input, context, items, imeAction)
        }
    }
}

/** Shows the item the user picked in Keyguard, if any, as the site is unknown. */
private fun buildSiteUnknownState(
    input: AutofillKeyboardInput,
    imeAction: ImeAction,
): AutofillKeyboardState {
    val packageName = input.editor?.packageName
        ?: return AutofillKeyboardState.Loading(imeAction)
    val pickedItem = input.pickedItem
    return if (pickedItem != null) {
        buildItemsState(
            input = input,
            context = AutofillKeyboardContext.manual(packageName),
            items = listOf(pickedItem),
            imeAction = imeAction,
        )
    } else {
        AutofillKeyboardState.SiteUnknown(
            packageName = packageName,
            autofillServiceEnabled = input.autofillServiceEnabled,
            imeAction = imeAction,
        )
    }
}

/** The items with the fill keys of the selected one, or its Fields view if the user opened it. */
private fun buildItemsState(
    input: AutofillKeyboardInput,
    context: AutofillKeyboardContext,
    items: List<AutofillKeyboardItem>,
    imeAction: ImeAction,
): AutofillKeyboardState {
    // The item picked in Keyguard is the user's choice by definition.
    val selected = input.pickedItem?.ref ?: input.selected
    val selectedItem = items.firstOrNull { it.ref == selected }
        ?: items.first()
    val fieldsTarget = input.editor?.let { editor ->
        FieldsTarget(
            inputSessionId = editor.inputSessionId,
            context = context,
            item = selectedItem.ref,
        )
    }
    if (fieldsTarget != null && fieldsTarget == input.fieldsTarget) {
        return AutofillKeyboardState.Fields(
            context = context,
            item = selectedItem,
            imeAction = imeAction,
        )
    }
    val keys = selectedItem.fillKeys()
    val suggested = when (input.editor?.fieldKind) {
        FieldKind.Username -> FillKey.Username
        FieldKind.Password -> FillKey.Password
        FieldKind.Code -> FillKey.Code
        FieldKind.Other,
        null,
        -> null
    }?.takeIf { it in keys }
    return AutofillKeyboardState.Items(
        context = context,
        items = items,
        selected = selectedItem.ref,
        keys = keys,
        suggested = suggested,
        fieldsKey = selectedItem.hasFieldsBeyond(keys),
        imeAction = imeAction,
    )
}

/** A fill key shows when the item has the field it types. */
private fun AutofillKeyboardItem.fillKeys(): List<FillKey> = FillKey.entries
    .filter { key -> fields.any { it.kind == key.fieldKind } }
