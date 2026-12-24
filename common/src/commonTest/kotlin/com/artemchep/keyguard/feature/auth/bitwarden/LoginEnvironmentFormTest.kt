package com.artemchep.keyguard.feature.auth.bitwarden

import com.artemchep.keyguard.feature.auth.common.textFieldHandle
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.presentation.editor.EditorActionIcon
import com.artemchep.keyguard.provider.bitwarden.ServerEnv
import com.artemchep.keyguard.provider.bitwarden.ServerHeader
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LoginEnvironmentFormTest {
    @Test
    fun frozenHeadersHaveNoStructuralActionsAndMovesUpdateTheMenus() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val rows = scope.headerRows(
            scope = "header",
            initial = listOf(ServerHeader("X-A", "first"), ServerHeader("X-B", "second")),
            initialType = { "header" },
            confirmationRouteFactory = ConfirmationRouteFactoryDefault,
            factories = listOf(HttpHeaderRowFactory(flowOf(false))),
            afterList = {},
            extra = { flowOf(listOf(LoginStateItem.Add("header.add", "Add", emptyList()))) },
        )
        val items = rows.items.first()
        val frozen = items.headerControls(readOnly = true)
        assertEquals(2, frozen.size)
        assertTrue(frozen.all { it is LoginStateItem.HttpHeader && it.options.isEmpty() })
        val first = items.headerControls(readOnly = false).first() as LoginStateItem.HttpHeader
        first.options.single { it.icon == EditorActionIcon.MoveDown }.onClick!!()
        val moved = rows.items.first { it.first().id != first.id }[1] as LoginStateItem.HttpHeader
        assertEquals(first.id, moved.id)
        assertTrue(moved.options.any { it.icon == EditorActionIcon.MoveUp })
        assertTrue(moved.options.none { it.icon == EditorActionIcon.MoveDown })
    }

    @Test
    fun submitReadsEndpointAndHeaderEditsBeforeRender() = runTest {
        val scope = AddStateTestScope(backgroundScope)
        val form = LoginEnvironmentForm(scope, ServerEnv())
        val header = with(HttpHeaderRowFactory(flowOf(false))) {
            scope.bind("header.initial.0", ServerHeader("X-Test", "before"))
        }
        fun capture() = form.capture(BitwardenLoginRegion.Custom, { listOfNotNull(header.read()) }, null, null)

        scope.textFieldHandle("login.server.base.url.text").onChange("vault.example.com")
        val value = scope.textFieldHandle("header.initial.0.text")
        value.onChange("after")
        assertEquals("https://vault.example.com", capture()?.baseUrl)
        assertEquals(listOf(ServerHeader("X-Test", "after")), capture()?.headers)
        value.onChange("é")
        assertNull(capture())
        value.onChange("ok")
        scope.textFieldHandle("header.initial.0.label").onChange(" ")
        assertNull(capture())
    }

    @Test
    fun discoveryResetsOverridesOnlyForADifferentServer() = runTest {
        val initial = ServerEnv(
            baseUrl = "https://vault.example.com",
            webVaultUrl = "web.example.com",
            apiUrl = "api.example.com",
            identityUrl = "identity.example.com",
            iconsUrl = "icons.example.com",
            notificationsUrl = "notifications.example.com",
        )
        val form = LoginEnvironmentForm(AddStateTestScope(backgroundScope), initial)
        fun capture() = form.capture(BitwardenLoginRegion.Custom, { emptyList() }, null, null)
        form.applyServer("https://vault.example.com/")
        assertEquals("https://identity.example.com", capture()?.identityUrl)
        form.api.handle.onChange("https://example.com?query")
        assertNull(capture())
        form.applyServer("https://other.example.com")
        assertEquals(ServerEnv(baseUrl = "https://other.example.com"), capture())
    }

    @Test
    fun selectionRequiresMatchingCertificateMetadataAndReadyHeadersOnlyForCustomServers() = runTest {
        val form = LoginEnvironmentForm(AddStateTestScope(backgroundScope), ServerEnv())
        val previous = ServerEnv.MutualTls.ImportedPkcs12("AQ==")
        val next = ServerEnv.MutualTls.ImportedPkcs12("Ag==")
        val custom = BitwardenLoginRegion.Custom
        assertNull(form.capture(custom, { null }, next, next))
        assertNull(form.capture(custom, { emptyList() }, next, previous))
        assertNull(form.capture(custom, { emptyList() }, next, null))
        assertEquals(next, form.capture(custom, { emptyList() }, next, next)?.mutualTls)
        val predefined = BitwardenLoginRegion.Predefined(ServerEnv.Region.EU)
        assertEquals(ServerEnv(region = ServerEnv.Region.EU), form.capture(predefined, { null }, next, previous))
    }
}
