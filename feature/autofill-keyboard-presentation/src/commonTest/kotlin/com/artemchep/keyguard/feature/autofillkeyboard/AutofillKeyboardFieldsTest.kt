package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AutofillKeyboardFieldsTest {
    private val github = context(
        packageName = BROWSER,
        webDomain = "github.com",
        source = ContextSource.Fresh,
        isBrowser = true,
    )

    private val username = builtInField(FieldDescriptorKind.Username)
    private val password = builtInField(FieldDescriptorKind.Password)
    private val code = builtInField(FieldDescriptorKind.OneTimeCode)
    private val digits = builtInField(FieldDescriptorKind.OneTimeCodeDigits)
    private val note = AutofillKeyboardField(
        ref = FieldRef.Custom(index = 0),
        kind = FieldDescriptorKind.Text,
        label = "Recovery email",
    )
    private val pin = AutofillKeyboardField(
        ref = FieldRef.Custom(index = 1),
        kind = FieldDescriptorKind.Hidden,
        label = "PIN",
    )

    private val next = AutofillKeyboardEffect.PerformEditorAction(ImeAction.Next)

    /** A login with a username, a password, a code and two custom fields. */
    private fun login(
        id: String = "a",
        reprompt: Boolean = false,
    ) = item(
        id = id,
        reprompt = reprompt,
        fields = listOf(username, password, code, digits, note, pin),
    )

    private fun fieldsInput(
        item: AutofillKeyboardItem = login(),
        imeAction: ImeAction = ImeAction.Next,
        moveToNextField: Boolean = true,
        grants: Set<ItemRef> = emptySet(),
        noPersonalizedLearning: Boolean = false,
    ) = input(
        editor = editor(imeAction = imeAction, inputSessionId = 42L)
            .copy(noPersonalizedLearning = noPersonalizedLearning),
        context = ContextResolution.Resolved(github),
        vault = VaultInput.Open(items = listOf(item), blocked = false),
        moveToNextField = moveToNextField,
        grants = grants,
    ).withFieldsOpen()

    private fun tap(
        field: AutofillKeyboardField,
        input: AutofillKeyboardInput = fieldsInput(),
    ) = AutofillKeyboardActions.onField(buildState(input), field.ref, input)

    private fun typeField(field: AutofillKeyboardField) = AutofillKeyboardEffect.TypeField(
        ref = ref("a"),
        fieldRef = field.ref,
        inputSessionId = 42L,
    )

    private val record = AutofillKeyboardEffect.RecordFill(
        ref = ref("a"),
        context = github,
    )

    private fun itemsState(vararg items: AutofillKeyboardItem) = assertIs<AutofillKeyboardState.Items>(
        buildState(input(vault = VaultInput.Open(items = items.toList(), blocked = false))),
    )

    @Test
    fun `open fields show the fields of the selected item`() {
        val b = login(id = "b")
        val state = buildState(
            input(
                editor = editor(imeAction = ImeAction.Next),
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = listOf(item("a"), b), blocked = false),
                selected = ref("b"),
            ).withFieldsOpen(),
        )
        assertEquals(
            AutofillKeyboardState.Fields(
                context = github,
                item = b,
                imeAction = ImeAction.Next,
            ),
            state,
        )
    }

    @Test
    fun `open fields show only where the items would`() {
        val target = openFieldsTarget(input(vault = VaultInput.Open(items = listOf(login()), blocked = false)))
        val states = listOf(
            input(vault = VaultInput.Locked, fieldsTarget = target),
            input(vault = VaultInput.Loading, fieldsTarget = target),
            input(vault = VaultInput.Open(items = emptyList(), blocked = false), fieldsTarget = target),
            input(vault = VaultInput.Open(items = listOf(login()), blocked = true), fieldsTarget = target),
            input(surface = AutofillKeyboardSurface.DeviceLocked, fieldsTarget = target),
        ).map(::buildState)
        states.forEach { state ->
            assertFalse(state is AutofillKeyboardState.Fields, "$state")
        }
    }

    @Test
    fun `fields key shows for fields the fill keys do not type`() {
        // The fill keys type all of it.
        val plain = item("a", fields = listOf(username, password))
        assertFalse(itemsState(plain).fieldsKey)
        // A custom field.
        val custom = item("a", fields = listOf(username, password, note))
        assertTrue(itemsState(custom).fieldsKey)
        // The code digit by digit.
        val totp = item("a", fields = listOf(username, password, code, digits))
        assertTrue(itemsState(totp).fieldsKey)
    }

    @Test
    fun `fields key shows for an item without fill keys`() {
        val card = item(
            id = "card",
            fields = listOf(
                builtInField(FieldDescriptorKind.CardholderName),
                builtInField(FieldDescriptorKind.CardNumber),
            ),
        )
        val state = itemsState(card)
        assertEquals(emptyList(), state.keys)
        assertTrue(state.fieldsKey)
        // Nothing to list.
        val empty = item("empty", hasUsername = false, hasPassword = false)
        assertFalse(itemsState(empty).fieldsKey)
    }

    @Test
    fun `fields key follows the selected item`() {
        val plain = item("a", fields = listOf(username, password))
        val custom = item("b", fields = listOf(username, password, note))
        val state = buildState(
            input(
                vault = VaultInput.Open(items = listOf(plain, custom), blocked = false),
                selected = ref("b"),
            ),
        )
        assertTrue(assertIs<AutofillKeyboardState.Items>(state).fieldsKey)
    }

    @Test
    fun `fields key opens the view for the editor context and item`() {
        val input = fieldsInput().copy(fieldsTarget = null)
        val target = AutofillKeyboardActions.onFields(buildState(input), input)
        assertEquals(
            FieldsTarget(
                inputSessionId = 42L,
                context = github,
                item = ref("a"),
            ),
            target,
        )
    }

    @Test
    fun `fields key does nothing without fields to show`() {
        val plain = item("a", fields = listOf(username))
        val input = input(vault = VaultInput.Open(items = listOf(plain), blocked = false))
        assertNull(AutofillKeyboardActions.onFields(buildState(input), input))
        val locked = input(vault = VaultInput.Locked)
        assertNull(AutofillKeyboardActions.onFields(buildState(locked), locked))
    }

    @Test
    fun `back closes only the fields view`() {
        assertTrue(AutofillKeyboardActions.onFieldsBack(buildState(fieldsInput())))
        assertFalse(AutofillKeyboardActions.onFieldsBack(buildState(fieldsInput().copy(fieldsTarget = null))))
    }

    @Test
    fun `fields view stays while the editor context and item stay`() {
        val input = fieldsInput()
        assertIs<AutofillKeyboardState.Fields>(buildState(input))
        // The vault re-emits and the settings change.
        val same = input.copy(
            vault = VaultInput.Open(items = listOf(login(), item("b")), blocked = false),
            settings = input.settings.copy(moveToNextField = false),
        )
        assertIs<AutofillKeyboardState.Fields>(buildState(same))
    }

    @Test
    fun `fields view closes with the editor`() {
        val input = fieldsInput()
        val restarted = input.copy(editor = input.editor?.copy(inputSessionId = 43L))
        assertIs<AutofillKeyboardState.Items>(buildState(restarted))
        assertIs<AutofillKeyboardState.Items>(buildState(input.copy(editor = null)))
    }

    @Test
    fun `fields view closes with the context`() {
        val input = fieldsInput()
        val other = input.copy(
            context = ContextResolution.Resolved(github.copy(webDomain = "gist.github.com")),
        )
        assertIs<AutofillKeyboardState.Items>(buildState(other))
        val sticky = input.copy(context = ContextResolution.Resolved(github.copy(source = ContextSource.Sticky)))
        assertIs<AutofillKeyboardState.Items>(buildState(sticky))
    }

    @Test
    fun `fields view closes with the selected item`() {
        val input = fieldsInput().copy(
            vault = VaultInput.Open(items = listOf(login(), login(id = "b")), blocked = false),
        )
        assertEquals(ref("a"), assertIs<AutofillKeyboardState.Fields>(buildState(input)).item.ref)
        assertIs<AutofillKeyboardState.Items>(buildState(input.copy(selected = ref("b"))))
        // A pick from Keyguard is the selection too.
        assertIs<AutofillKeyboardState.Items>(buildState(input.copy(pickedItem = item("picked"))))
    }

    @Test
    fun `fields key does nothing where the items do not show`() {
        listOf(
            fieldsInput().copy(fieldsTarget = null, vault = VaultInput.Locked),
            fieldsInput().copy(fieldsTarget = null, context = ContextResolution.SiteUnknown),
        ).forEach { input ->
            assertNull(AutofillKeyboardActions.onFields(buildState(input), input))
        }
    }

    @Test
    fun `field types and moves to the next field when the field asks for it`() {
        assertEquals(listOf(typeField(note), record, next), tap(note))
        assertEquals(listOf(typeField(username), record, next), tap(username))
    }

    @Test
    fun `field without next only types`() {
        listOf(ImeAction.None, ImeAction.Go, ImeAction.Done, ImeAction.Send, ImeAction.Search).forEach { imeAction ->
            assertEquals(
                listOf(typeField(pin), record),
                tap(pin, fieldsInput(imeAction = imeAction)),
                "$imeAction",
            )
        }
        assertEquals(listOf(typeField(pin), record), tap(pin, fieldsInput(moveToNextField = false)))
    }

    @Test
    fun `field never switches back`() {
        val noTotp = item("a", fields = listOf(username, password))
        val effects = tap(password, fieldsInput(item = noTotp, imeAction = ImeAction.Go))
        assertEquals(listOf(typeField(password), record), effects)
        assertTrue(effects.none { it is AutofillKeyboardEffect.SwitchBack })
    }

    @Test
    fun `field records no use when the field asks not to learn`() {
        assertEquals(listOf(typeField(note), next), tap(note, fieldsInput(noPersonalizedLearning = true)))
    }

    @Test
    fun `field of a re-prompt item without a grant opens verification`() {
        val input = fieldsInput(item = login(reprompt = true))
        assertEquals(listOf(AutofillKeyboardEffect.OpenVerify(ref("a"), github)), tap(note, input))
        assertEquals(listOf(AutofillKeyboardEffect.OpenVerify(ref("a"), github)), tap(digits, input))
    }

    @Test
    fun `field of a re-prompt item with a grant types`() {
        val input = fieldsInput(item = login(reprompt = true), grants = setOf(ref("a")))
        assertEquals(listOf(typeField(note), record, next), tap(note, input))
    }

    @Test
    fun `digits type the code digit by digit and move on by themselves`() {
        val typeDigits = AutofillKeyboardEffect.TypeDigits(ref = ref("a"), inputSessionId = 42L)
        assertEquals(listOf(typeDigits, record), tap(digits))
        assertEquals(listOf(typeDigits), tap(digits, fieldsInput(noPersonalizedLearning = true)))
    }

    @Test
    fun `field the item lacks does nothing`() {
        val missing = AutofillKeyboardField(
            ref = FieldRef.Custom(index = 7),
            kind = FieldDescriptorKind.Text,
            label = null,
        )
        assertEquals(emptyList(), tap(missing))
    }

    @Test
    fun `field outside the fields view does nothing`() {
        val items = fieldsInput().copy(fieldsTarget = null)
        assertEquals(emptyList(), AutofillKeyboardActions.onField(buildState(items), note.ref, items))
        val noEditor = fieldsInput().copy(editor = null)
        assertEquals(emptyList(), AutofillKeyboardActions.onField(buildState(noEditor), note.ref, noEditor))
    }

    @Test
    fun `search from the fields view opens the picker`() {
        assertEquals(
            listOf(AutofillKeyboardEffect.OpenPicker(github)),
            AutofillKeyboardActions.onSearch(buildState(fieldsInput())),
        )
    }

    @Test
    fun `custom fields are pointed to by index only`() {
        assertFailsWith<IllegalArgumentException> { FieldRef.BuiltIn(FieldDescriptorKind.Text) }
        assertFailsWith<IllegalArgumentException> { FieldRef.BuiltIn(FieldDescriptorKind.Hidden) }
    }
}
