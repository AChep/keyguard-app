package com.artemchep.keyguard.feature.autofillkeyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class BuildStateTest {
    private val github = context(
        packageName = BROWSER,
        webDomain = "github.com",
        source = ContextSource.Fresh,
        isBrowser = true,
    )

    private fun openVault(vararg items: AutofillKeyboardItem) = VaultInput.Open(
        items = items.toList(),
        blocked = false,
    )

    private fun itemsState(
        vararg items: AutofillKeyboardItem,
        fieldKind: FieldKind = FieldKind.Other,
        selected: ItemRef? = null,
    ): AutofillKeyboardState.Items {
        val state = buildState(
            input(
                editor = editor(fieldKind = fieldKind),
                vault = openVault(*items),
                selected = selected,
            ),
        )
        return assertIs<AutofillKeyboardState.Items>(state)
    }

    @Test
    fun `own app switches away and shows nothing else`() {
        val state = buildState(
            input(
                surface = AutofillKeyboardSurface.OwnApp,
                editor = editor(imeAction = ImeAction.Done),
                vault = openVault(item("a")),
            ),
        )
        assertEquals(
            AutofillKeyboardState.SwitchAway(ImeAction.Done),
            state,
        )
    }

    @Test
    fun `device lock screen switches away and shows nothing else`() {
        listOf(VaultInput.Loading, VaultInput.Locked, openVault(item("a"))).forEach { vault ->
            val state = buildState(
                input(
                    surface = AutofillKeyboardSurface.DeviceLocked,
                    vault = vault,
                ),
            )
            assertEquals(
                AutofillKeyboardState.SwitchAway(ImeAction.None),
                state,
            )
        }
    }

    @Test
    fun `loading vault shows loading`() {
        val state = buildState(input(vault = VaultInput.Loading))
        assertEquals(AutofillKeyboardState.Loading(ImeAction.None), state)
    }

    @Test
    fun `pending context shows loading`() {
        val state = buildState(
            input(
                editor = editor(packageName = BROWSER, imeAction = ImeAction.Next),
                context = ContextResolution.Pending(untilMs = STARTED_AT + 700L),
            ),
        )
        assertEquals(AutofillKeyboardState.Loading(ImeAction.Next), state)
    }

    @Test
    fun `no editor shows loading`() {
        val state = buildState(input(editor = null, context = null))
        assertEquals(AutofillKeyboardState.Loading(ImeAction.None), state)
    }

    @Test
    fun `locked vault shows locked with the context if known`() {
        assertEquals(
            AutofillKeyboardState.Locked(github, ImeAction.None),
            buildState(
                input(
                    context = ContextResolution.Resolved(github),
                    vault = VaultInput.Locked,
                ),
            ),
        )
        assertEquals(
            AutofillKeyboardState.Locked(null, ImeAction.None),
            buildState(
                input(
                    context = ContextResolution.Pending(untilMs = STARTED_AT + 700L),
                    vault = VaultInput.Locked,
                ),
            ),
        )
    }

    @Test
    fun `blocked context shows blocked even with items`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = listOf(item("a")), blocked = true),
            ),
        )
        assertEquals(AutofillKeyboardState.Blocked(github, ImeAction.None), state)
    }

    @Test
    fun `unknown site shows whether the autofill service is enabled`() {
        listOf(true, false).forEach { enabled ->
            val state = buildState(
                input(
                    context = ContextResolution.SiteUnknown,
                    autofillServiceEnabled = enabled,
                ),
            )
            assertEquals(AutofillKeyboardState.SiteUnknown(APP, enabled, ImeAction.None), state)
        }
    }

    @Test
    fun `no matching items shows empty`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = openVault(),
            ),
        )
        assertEquals(AutofillKeyboardState.Empty(github, ImeAction.None), state)
    }

    @Test
    fun `matching items show the items in their order`() {
        val items = listOf(item("a"), item("b"), item("c"))
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = items, blocked = false),
            ),
        )
        assertIs<AutofillKeyboardState.Items>(state)
        assertEquals(github, state.context)
        assertEquals(items, state.items)
    }

    @Test
    fun `keys show only the fields the item has`() {
        assertEquals(
            listOf(FillKey.Username, FillKey.Password, FillKey.Code),
            itemsState(item("a", hasTotp = true)).keys,
        )
        assertEquals(
            listOf(FillKey.Username, FillKey.Password),
            itemsState(item("a")).keys,
        )
        assertEquals(
            listOf(FillKey.Username),
            itemsState(item("a", hasPassword = false)).keys,
        )
        assertEquals(
            listOf(FillKey.Password, FillKey.Code),
            itemsState(item("a", hasUsername = false, hasTotp = true)).keys,
        )
        assertEquals(
            emptyList<FillKey>(),
            itemsState(item("a", hasUsername = false, hasPassword = false)).keys,
        )
    }

    @Test
    fun `keys follow the selected item`() {
        val state = itemsState(
            item("a", hasTotp = false),
            item("b", hasTotp = true),
            selected = ref("b"),
        )
        assertEquals(listOf(FillKey.Username, FillKey.Password, FillKey.Code), state.keys)
    }

    @Test
    fun `suggested key follows the field kind`() {
        val totp = item("a", hasTotp = true)
        assertEquals(FillKey.Username, itemsState(totp, fieldKind = FieldKind.Username).suggested)
        assertEquals(FillKey.Password, itemsState(totp, fieldKind = FieldKind.Password).suggested)
        assertEquals(FillKey.Code, itemsState(totp, fieldKind = FieldKind.Code).suggested)
        assertEquals(null, itemsState(totp, fieldKind = FieldKind.Other).suggested)
    }

    @Test
    fun `suggested key is null when the item lacks it`() {
        assertEquals(null, itemsState(item("a"), fieldKind = FieldKind.Code).suggested)
        assertEquals(
            null,
            itemsState(item("a", hasUsername = false), fieldKind = FieldKind.Username).suggested,
        )
        assertEquals(
            null,
            itemsState(item("a", hasPassword = false), fieldKind = FieldKind.Password).suggested,
        )
    }

    @Test
    fun `selection is the user choice while it is among the items`() {
        val state = itemsState(item("a"), item("b"), selected = ref("b"))
        assertEquals(ref("b"), state.selected)
        assertEquals(item("b"), state.selectedItem)
    }

    @Test
    fun `selection falls back to the first item`() {
        assertEquals(ref("a"), itemsState(item("a"), item("b"), selected = ref("gone")).selected)
        assertEquals(ref("a"), itemsState(item("a"), item("b"), selected = null).selected)
    }

    @Test
    fun `picked item joins the matched items and wins the selection`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = openVault(item("a"), item("b")),
                selected = ref("picked"),
                pickedItem = item("picked", hasTotp = true),
            ),
        )
        assertIs<AutofillKeyboardState.Items>(state)
        assertEquals(github, state.context)
        assertEquals(listOf(item("picked", hasTotp = true), item("a"), item("b")), state.items)
        assertEquals(ref("picked"), state.selected)
        assertEquals(listOf(FillKey.Username, FillKey.Password, FillKey.Code), state.keys)
    }

    @Test
    fun `picked item that is also matched shows once`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = openVault(item("a"), item("b")),
                pickedItem = item("b"),
            ),
        )
        assertIs<AutofillKeyboardState.Items>(state)
        assertEquals(listOf(item("b"), item("a")), state.items)
        assertEquals(ref("b"), state.selected)
    }

    @Test
    fun `picked item shows where nothing matches`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = openVault(),
                pickedItem = item("picked"),
            ),
        )
        assertIs<AutofillKeyboardState.Items>(state)
        assertEquals(listOf(item("picked")), state.items)
    }

    @Test
    fun `picked item is refused in a blocked context`() {
        val state = buildState(
            input(
                context = ContextResolution.Resolved(github),
                vault = VaultInput.Open(items = emptyList(), blocked = true),
                pickedItem = item("picked"),
            ),
        )
        assertEquals(AutofillKeyboardState.Blocked(github, ImeAction.None), state)
    }

    @Test
    fun `unknown site with a picked item shows it in the manual context`() {
        val state = buildState(
            input(
                editor = editor(packageName = BROWSER, fieldKind = FieldKind.Password),
                context = ContextResolution.SiteUnknown,
                vault = openVault(),
                selected = ref("picked"),
                pickedItem = item("picked"),
            ),
        )
        assertIs<AutofillKeyboardState.Items>(state)
        assertEquals(
            AutofillKeyboardContext(
                packageName = BROWSER,
                webDomain = null,
                webScheme = null,
                webView = null,
                source = ContextSource.Manual,
                isBrowser = true,
            ),
            state.context,
        )
        assertEquals(ContextKey(packageName = BROWSER, webDomain = null), state.context.key)
        assertEquals(null, state.context.applicationIdForMatching)
        assertEquals(listOf(item("picked")), state.items)
        assertEquals(ref("picked"), state.selected)
        assertEquals(FillKey.Password, state.suggested)
    }

    @Test
    fun `every state exposes the editor action`() {
        val editor = editor(imeAction = ImeAction.Go)
        val inputs = listOf(
            input(editor = editor, surface = AutofillKeyboardSurface.OwnApp),
            input(editor = editor, vault = VaultInput.Loading),
            input(editor = editor, vault = VaultInput.Locked),
            input(editor = editor, vault = VaultInput.Open(listOf(item("a")), blocked = true)),
            input(editor = editor, context = ContextResolution.SiteUnknown),
            input(editor = editor, vault = openVault()),
            input(editor = editor, vault = openVault(item("a"))),
            input(editor = editor, vault = openVault(item("a"))).withFieldsOpen(),
        )
        val states = inputs.map(::buildState)
        assertEquals(
            listOf(
                AutofillKeyboardState.SwitchAway::class,
                AutofillKeyboardState.Loading::class,
                AutofillKeyboardState.Locked::class,
                AutofillKeyboardState.Blocked::class,
                AutofillKeyboardState.SiteUnknown::class,
                AutofillKeyboardState.Empty::class,
                AutofillKeyboardState.Items::class,
                AutofillKeyboardState.Fields::class,
            ),
            states.map { it::class },
        )
        states.forEach { state ->
            assertEquals(ImeAction.Go, state.imeAction)
        }
    }
}
