package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutofillKeyboardActionsTest {
    private val github = context(
        packageName = BROWSER,
        webDomain = "github.com",
        source = ContextSource.Fresh,
        isBrowser = true,
    )

    private val next = AutofillKeyboardEffect.PerformEditorAction(ImeAction.Next)

    private val switchBackEffect = AutofillKeyboardEffect.SwitchBack

    private fun fill(
        key: FillKey,
        item: AutofillKeyboardItem = item("a"),
        imeAction: ImeAction = ImeAction.Next,
        moveToNextField: Boolean = true,
        switchBack: Boolean = true,
        grants: Set<ItemRef> = emptySet(),
    ): List<AutofillKeyboardEffect> {
        val input = input(
            editor = editor(imeAction = imeAction, inputSessionId = 42L),
            context = ContextResolution.Resolved(github),
            vault = VaultInput.Open(items = listOf(item), blocked = false),
            moveToNextField = moveToNextField,
            switchBack = switchBack,
            grants = grants,
        )
        return AutofillKeyboardActions.onFillKey(buildState(input), key, input)
    }

    private fun type(
        key: FillKey,
        id: String = "a",
    ) = AutofillKeyboardEffect.TypeField(
        ref = ref(id),
        fieldRef = FieldRef.BuiltIn(key.fieldKind),
        inputSessionId = 42L,
    )

    private fun record(
        id: String = "a",
        context: AutofillKeyboardContext = github,
    ) = AutofillKeyboardEffect.RecordFill(
        ref = ref(id),
        context = context,
    )

    @Test
    fun `re-prompt item without a grant opens verification`() {
        val effects = fill(FillKey.Password, item = item("a", reprompt = true))
        assertEquals(listOf(AutofillKeyboardEffect.OpenVerify(ref("a"), github)), effects)
    }

    @Test
    fun `re-prompt item with a grant types`() {
        val effects = fill(
            key = FillKey.Username,
            item = item("a", reprompt = true),
            grants = setOf(ref("a")),
        )
        assertEquals(listOf(type(FillKey.Username), record(), next), effects)
    }

    @Test
    fun `re-prompt grant of another item does not apply`() {
        val effects = fill(
            key = FillKey.Username,
            item = item("a", reprompt = true),
            grants = setOf(ref("b")),
        )
        assertEquals(listOf(AutofillKeyboardEffect.OpenVerify(ref("a"), github)), effects)
    }

    @Test
    fun `username moves to the next field when the field asks for it`() {
        assertEquals(listOf(type(FillKey.Username), record(), next), fill(FillKey.Username))
        assertEquals(
            listOf(type(FillKey.Username), record()),
            fill(FillKey.Username, moveToNextField = false),
        )
    }

    @Test
    fun `code moves to the next field when the field asks for it`() {
        val totp = item("a", hasTotp = true)
        assertEquals(listOf(type(FillKey.Code), record(), next), fill(FillKey.Code, item = totp))
        assertEquals(
            listOf(type(FillKey.Code), record()),
            fill(FillKey.Code, item = totp, moveToNextField = false),
        )
    }

    @Test
    fun `username and code never switch back`() {
        val totp = item("a", hasTotp = true)
        assertEquals(listOf(type(FillKey.Username), record()), fill(FillKey.Username, imeAction = ImeAction.Done))
        assertEquals(listOf(type(FillKey.Code), record()), fill(FillKey.Code, item = totp, imeAction = ImeAction.Done))
    }

    @Test
    fun `password without a code switches back`() {
        assertEquals(
            listOf(type(FillKey.Password), record(), switchBackEffect),
            fill(FillKey.Password, imeAction = ImeAction.Go),
        )
    }

    @Test
    fun `password without a code moves to the next field and then switches back`() {
        assertEquals(
            listOf(type(FillKey.Password), record(), next, switchBackEffect),
            fill(FillKey.Password),
        )
    }

    @Test
    fun `password without a code stays when switching back is off`() {
        assertEquals(
            listOf(type(FillKey.Password), record()),
            fill(FillKey.Password, imeAction = ImeAction.Go, switchBack = false),
        )
        assertEquals(
            listOf(type(FillKey.Password), record(), next),
            fill(FillKey.Password, switchBack = false),
        )
    }

    @Test
    fun `password with a code moves to the next field`() {
        val effects = fill(FillKey.Password, item = item("a", hasTotp = true))
        assertEquals(listOf(type(FillKey.Password), record(), next), effects)
    }

    @Test
    fun `password with a code never switches back`() {
        val totp = item("a", hasTotp = true)
        assertEquals(
            listOf(type(FillKey.Password), record()),
            fill(FillKey.Password, item = totp, moveToNextField = false),
        )
        assertEquals(
            listOf(type(FillKey.Password), record()),
            fill(FillKey.Password, item = totp, imeAction = ImeAction.Go),
        )
    }

    @Test
    fun `fill never runs a submitting action`() {
        val totp = item("a", hasTotp = true)
        listOf(ImeAction.Go, ImeAction.Done, ImeAction.Send, ImeAction.Search).forEach { imeAction ->
            FillKey.entries.forEach { key ->
                val effects = fill(key, item = totp, imeAction = imeAction)
                assertTrue(
                    effects.none { it is AutofillKeyboardEffect.PerformEditorAction },
                    "$key with $imeAction gave $effects",
                )
            }
        }
    }

    @Test
    fun `fill types into the input session of the editor`() {
        val effects = fill(FillKey.Username, imeAction = ImeAction.None)
        assertEquals(listOf(type(FillKey.Username), record()), effects)
    }

    @Test
    fun `fill types the selected item`() {
        val input = input(
            editor = editor(inputSessionId = 42L),
            vault = VaultInput.Open(items = listOf(item("a"), item("b")), blocked = false),
            selected = ref("b"),
        )
        val effects = AutofillKeyboardActions.onFillKey(buildState(input), FillKey.Username, input)
        assertEquals(listOf(type(FillKey.Username, id = "b"), record(id = "b", context = context())), effects)
    }

    @Test
    fun `fill records no use when the field asks not to learn`() {
        val input = input(
            editor = editor(imeAction = ImeAction.Next, inputSessionId = 42L).copy(
                noPersonalizedLearning = true,
            ),
            context = ContextResolution.Resolved(github),
        )
        val effects = AutofillKeyboardActions.onFillKey(buildState(input), FillKey.Username, input)
        assertEquals(listOf(type(FillKey.Username), next), effects)
    }

    @Test
    fun `fill records the use in the manual context of a picked item`() {
        val input = input(
            editor = editor(packageName = BROWSER, imeAction = ImeAction.None, inputSessionId = 42L),
            context = ContextResolution.SiteUnknown,
            selected = ref("b"),
            pickedItem = item("b"),
        )
        val effects = AutofillKeyboardActions.onFillKey(buildState(input), FillKey.Username, input)
        assertEquals(
            listOf(
                type(FillKey.Username, id = "b"),
                record(id = "b", context = AutofillKeyboardContext.manual(BROWSER)),
            ),
            effects,
        )
    }

    @Test
    fun `fill key the item lacks does nothing`() {
        assertEquals(emptyList(), fill(FillKey.Code))
        assertEquals(emptyList(), fill(FillKey.Password, item = item("a", hasPassword = false)))
    }

    @Test
    fun `fill key outside the items state does nothing`() {
        val input = input(vault = VaultInput.Locked)
        assertEquals(emptyList(), AutofillKeyboardActions.onFillKey(buildState(input), FillKey.Username, input))
    }

    @Test
    fun `action key forwards the editor action`() {
        listOf(ImeAction.Go, ImeAction.Done, ImeAction.Send, ImeAction.Next).forEach { imeAction ->
            val state = buildState(input(editor = editor(imeAction = imeAction)))
            assertEquals(
                listOf(AutofillKeyboardEffect.PerformEditorAction(imeAction)),
                AutofillKeyboardActions.onAction(state),
            )
        }
    }

    @Test
    fun `action key does nothing for a field with no action`() {
        val state = buildState(input(editor = editor(imeAction = ImeAction.None)))
        assertEquals(emptyList(), AutofillKeyboardActions.onAction(state))
    }

    @Test
    fun `search opens the picker in the context`() {
        val items = buildState(input(context = ContextResolution.Resolved(github)))
        assertEquals(listOf(AutofillKeyboardEffect.OpenPicker(github)), AutofillKeyboardActions.onSearch(items))

        val empty = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = emptyList(), blocked = false),
            ),
        )
        assertEquals(listOf(AutofillKeyboardEffect.OpenPicker(github)), AutofillKeyboardActions.onSearch(empty))

        val locked = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Locked,
            ),
        )
        assertEquals(listOf(AutofillKeyboardEffect.OpenPicker(github)), AutofillKeyboardActions.onSearch(locked))
    }

    @Test
    fun `search from an unknown site opens the picker for the browser`() {
        val siteUnknown = buildState(
            input(
                editor = editor(packageName = BROWSER),
                context = ContextResolution.SiteUnknown,
            ),
        )
        val effects = AutofillKeyboardActions.onSearch(siteUnknown)
        assertEquals(
            listOf(AutofillKeyboardEffect.OpenPicker(AutofillKeyboardContext.manual(BROWSER))),
            effects,
        )
        // The pick is kept under the key that the unknown site looks up.
        val picker = effects.single() as AutofillKeyboardEffect.OpenPicker
        assertEquals(ContextKey(packageName = BROWSER, webDomain = null), picker.context.key)
    }

    @Test
    fun `search without a context is refused while locked`() {
        val state = buildState(
            input(
                editor = editor(packageName = BROWSER),
                context = ContextResolution.SiteUnknown,
                vault = VaultInput.Locked,
            ),
        )
        assertEquals(emptyList(), AutofillKeyboardActions.onSearch(state))
    }

    @Test
    fun `search is refused in a blocked context`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = listOf(item("a")), blocked = true),
            ),
        )
        assertEquals(emptyList(), AutofillKeyboardActions.onSearch(state))
    }

    @Test
    fun `unlock opens unlock in the context`() {
        val locked = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Locked,
            ),
        )
        assertEquals(listOf(AutofillKeyboardEffect.OpenUnlock(github)), AutofillKeyboardActions.onUnlock(locked))
        assertEquals(emptyList(), AutofillKeyboardActions.onUnlock(buildState(input())))
    }

    @Test
    fun `utility keys map to their effects`() {
        val state = buildState(input())
        assertEquals(listOf(AutofillKeyboardEffect.Lock), AutofillKeyboardActions.onLock(state))
        assertEquals(listOf(AutofillKeyboardEffect.DeleteBackward), AutofillKeyboardActions.onBackspace(state))
        assertEquals(
            listOf(AutofillKeyboardEffect.SwitchBack),
            AutofillKeyboardActions.onSwitch(),
        )
        assertEquals(
            listOf(AutofillKeyboardEffect.ShowInputMethodPicker),
            AutofillKeyboardActions.onSwitchLongPress(),
        )
    }

    @Test
    fun `switch away panel only offers switching`() {
        val input = input(
            surface = AutofillKeyboardSurface.DeviceLocked,
            editor = editor(imeAction = ImeAction.Next),
        )
        val state = buildState(input)
        assertEquals(emptyList(), AutofillKeyboardActions.onFillKey(state, FillKey.Password, input))
        assertEquals(emptyList(), AutofillKeyboardActions.onSearch(state))
        assertEquals(emptyList(), AutofillKeyboardActions.onUnlock(state))
        assertEquals(emptyList(), AutofillKeyboardActions.onLock(state))
        assertEquals(emptyList(), AutofillKeyboardActions.onBackspace(state))
        assertEquals(emptyList(), AutofillKeyboardActions.onAction(state))
        assertNull(AutofillKeyboardActions.onSelect(state, ref("a")))
    }

    @Test
    fun `select returns the choice under the context key`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = listOf(item("a"), item("b")), blocked = false),
            ),
        )
        assertEquals(
            AutofillKeyboardSelection(
                key = ContextKey(packageName = BROWSER, webDomain = "github.com"),
                ref = ref("b"),
            ),
            AutofillKeyboardActions.onSelect(state, ref("b")),
        )
        assertNull(AutofillKeyboardActions.onSelect(state, ref("gone")))
    }
}
