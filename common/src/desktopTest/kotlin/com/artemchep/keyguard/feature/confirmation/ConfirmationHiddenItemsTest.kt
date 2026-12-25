package com.artemchep.keyguard.feature.confirmation

import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.file.FileService
import com.artemchep.keyguard.feature.auth.keyguard.KeyguardProducerTestScope
import com.artemchep.keyguard.feature.auth.keyguard.keyguardTestProxy
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.RouteResultTransmitter
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfirmationHiddenItemsTest {
    @Test
    fun `a restored dialog discards late file results after the original dialog closed`() {
        val received = mutableListOf<ConfirmationResult>()
        val discarded = mutableListOf<ConfirmationResult>()
        val receive = confirmationReceiver(discarded::add, received::add)
        val late = ConfirmationResult.Confirm(mapOf("file" to "late"))
        receive(ConfirmationResult.Deny)
        receive(late)
        assertEquals(listOf<ConfirmationResult>(ConfirmationResult.Deny), received)
        assertEquals(listOf<ConfirmationResult>(late), discarded)
    }

    @Test
    fun `form error explains a disabled confirm until an option is selected`() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val states = screen.create().confirmationStateProducer(
            args = ConfirmationRoute.Args(
                items = listOf(
                    ConfirmationRoute.Args.Item.EnumItem(
                        key = "mode",
                        value = "none",
                        items = listOf("none", "view").map {
                            ConfirmationRoute.Args.Item.EnumItem.Item(key = it, title = it)
                        },
                    ),
                ),
                validate = { values ->
                    if (values["mode"] == "none") mapOf("selection" to TextHolder.Value("Choose")) else emptyMap()
                },
                lazyItems = true,
            ),
            transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                override fun invoke(unit: ConfirmationResult) = Unit
            },
            fileService = keyguardTestProxy<FileService> { method, _ -> error("Unexpected file operation: $method") },
        ).stateIn(screen.scope, SharingStarted.Eagerly, null)
        val initial = states.await { it.isNotEmpty() }
        assertNull(initial.onConfirm)
        assertEquals("Choose", initial.formError)
        initial.selectMode("view")
        val chosen = states.await { it.single().value == "view" }
        assertNull(chosen.formError)
        assertNotNull(chosen.onConfirm)
    }

    @Test
    fun `a menu item is empty only on the option that stands for no choice`() = runTest {
        val screen = KeyguardProducerTestScope(this)
        val states = screen.create().confirmationStateProducer(
            args = ConfirmationRoute.Args(
                items = listOf(
                    ConfirmationRoute.Args.Item.EnumItem(
                        key = "mode",
                        value = "none",
                        items = listOf("none", "view").map {
                            ConfirmationRoute.Args.Item.EnumItem.Item(key = it, title = it)
                        },
                        menu = ConfirmationRoute.Args.Item.EnumItem.Menu(emptyKey = "none"),
                    ),
                    ConfirmationRoute.Args.Item.EnumItem(key = "chips", value = "a", items = emptyList()),
                ),
            ),
            transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                override fun invoke(unit: ConfirmationResult) = Unit
            },
            fileService = keyguardTestProxy<FileService> { method, _ -> error("Unexpected file operation: $method") },
        ).stateIn(screen.scope, SharingStarted.Eagerly, null)
        fun ConfirmationState.menus() = items.getOrNull()!!.map { (it as ConfirmationState.Item.EnumItem).menu }
        val initial = states.await { it.isNotEmpty() }
        assertEquals(listOf(ConfirmationState.Item.EnumItem.Menu(empty = true), null), initial.menus())
        initial.selectMode("view")
        val chosen = states.await { it.first().value == "view" }
        assertEquals(ConfirmationState.Item.EnumItem.Menu(empty = false), chosen.menus().first())
    }

    @Test
    fun `hidden item is skipped by validation and confirm, and keeps its text`() = runTest {
        val screen = KeyguardProducerTestScope(this)
        var result: ConfirmationResult? = null
        val states = screen.create().confirmationStateProducer(
            args = ConfirmationRoute.Args(
                items = listOf(
                    ConfirmationRoute.Args.Item.EnumItem(
                        key = "mode",
                        value = "a",
                        items = listOf("a", "b").map {
                            ConfirmationRoute.Args.Item.EnumItem.Item(key = it, title = it)
                        },
                    ),
                    ConfirmationRoute.Args.Item.StringItem(key = "host", title = "Host", canBeEmpty = false),
                ),
                hidden = { data -> if (data["mode"] == "a") setOf("host") else emptySet() },
            ),
            transmitter = object : RouteResultTransmitter<ConfirmationResult> {
                override fun invoke(unit: ConfirmationResult) { result = unit }
            },
            fileService = keyguardTestProxy<FileService> { method, _ -> error("Unexpected file operation: $method") },
        ).stateIn(screen.scope, SharingStarted.Eagerly, null)

        val hidden = states.await { it.size == 1 }
        assertNull(hidden.host())
        hidden.onConfirm!!.invoke()
        assertEquals(mapOf<String, Any?>("mode" to "a"), (result as ConfirmationResult.Confirm).data)

        hidden.selectMode("b")
        val blank = states.await { it.size == 2 }
        assertNull(blank.onConfirm)
        blank.host()!!.state.onChange!!.invoke("proxy.example.com")

        states.await { items -> items.any { it.key == "host" && it.value == "proxy.example.com" } }
            .selectMode("a")
        val rehidden = states.await { it.size == 1 }
        assertNotNull(rehidden.onConfirm)
        rehidden.selectMode("b")
        val shown = states.await { it.size == 2 }
        assertEquals("proxy.example.com", shown.host()!!.value)
        assertNotNull(shown.onConfirm)
        assertTrue(screen.errors.isEmpty(), "Unexpected errors: ${screen.errors}")
    }
}

private suspend fun StateFlow<ConfirmationState?>.await(
    predicate: (List<ConfirmationState.Item>) -> Boolean,
) = withTimeout(5_000) {
    filterNotNull().first { it.items.getOrNull()?.let(predicate) == true }
}

private fun ConfirmationState.selectMode(key: String) {
    val mode = items.getOrNull()!!.first() as ConfirmationState.Item.EnumItem
    mode.items.single { it.key == key }.onClick!!.invoke()
}

private fun ConfirmationState.host() = items.getOrNull()!!
    .firstNotNullOfOrNull { it as? ConfirmationState.Item.StringItem }
