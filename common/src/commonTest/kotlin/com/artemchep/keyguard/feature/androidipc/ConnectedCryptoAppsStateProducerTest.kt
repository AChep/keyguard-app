package com.artemchep.keyguard.feature.androidipc

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.ShapeState
import com.artemchep.keyguard.common.model.getOrNull
import com.artemchep.keyguard.common.service.androidipc.AndroidIpcRegisteredApp
import com.artemchep.keyguard.common.service.androidipc.AndroidIpcRegistrationService
import com.artemchep.keyguard.common.service.backup.FixedDateFormatter
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.common.util.UniqueKeyBuilder
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.add.AddStateTestScope
import com.artemchep.keyguard.feature.navigation.NavigationIntent
import com.artemchep.keyguard.feature.navigation.RouteResultReceiver
import com.artemchep.keyguard.feature.navigation.state.RememberStateFlowScope
import com.artemchep.keyguard.feature.search.search.mapListShape
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.connected_crypto_apps_unknown
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectedCryptoAppsStateProducerTest {
    @Test
    fun `unique package names are used as keys`() {
        assertEquals(
            listOf(
                "com.example.alpha",
                "com.example.beta",
            ),
            connectedCryptoAppKeysForTest(
                packageNames = listOf(
                    "com.example.alpha",
                    "com.example.beta",
                ),
            ),
        )
    }

    @Test
    fun `duplicate package names receive unique deterministic suffixes`() {
        assertEquals(
            listOf(
                "com.example.client",
                "com.example.client#1",
                "com.example.other",
                "com.example.client#2",
            ),
            connectedCryptoAppKeysForTest(
                packageNames = listOf(
                    "com.example.client",
                    "com.example.client",
                    "com.example.other",
                    "com.example.client",
                ),
            ),
        )
    }

    @Test
    fun `app list receives grouped item shapes`() = runTest {
        val apps = AddStateTestScope(backgroundScope).producedApps(TestRegistrations())

        assertEquals(
            listOf("com.example.client", "com.example.client#1", "com.example.other"),
            apps.map { it.key },
        )
        assertEquals(
            listOf(ShapeState.START, ShapeState.CENTER, ShapeState.END),
            apps.map { it.shapeState },
        )
        val unknown = Res.string.connected_crypto_apps_unknown.key
        assertEquals(listOf("at 1", "at 2", unknown), apps.map { it.registeredAt })
        assertEquals(listOf(unknown, "at 20", "at 30"), apps.map { it.lastUsedAt })
    }

    @Test
    fun `confirming a revocation revokes the package of that row`() = runTest {
        val registrations = TestRegistrations()
        val base = AddStateTestScope(backgroundScope)
        val screen = object : RememberStateFlowScope by base {
            override fun action(block: suspend () -> Unit) {
                screenScope.launch { block() }
            }
        }
        val apps = screen.producedApps(registrations)

        fun answer(result: ConfirmationResult) {
            apps.last().onRevoke()
            runCurrent()
            val intent = base.intents.last() as NavigationIntent.NavigateToRoute

            @Suppress("UNCHECKED_CAST")
            val receiver = intent.route as RouteResultReceiver<ConfirmationResult>
            receiver.resultTransmitter(result)
            runCurrent()
        }

        answer(ConfirmationResult.Deny)
        assertEquals(emptyList<String>(), registrations.revoked)
        answer(ConfirmationResult.Confirm(emptyMap()))
        assertEquals(listOf("com.example.other"), registrations.revoked)
    }

    @Test
    fun `single app receives a complete shape`() {
        val apps = listOf(
            connectedCryptoApp("com.example.alpha"),
        ).mapListShape()

        assertEquals(ShapeState.ALL, apps.single().shapeState)
    }
}

private const val UNKNOWN_DATE = -1L

/** Three registered apps, two of which share a package. */
private class TestRegistrations : AndroidIpcRegistrationService {
    val revoked = mutableListOf<String>()

    override fun registrations() = flowOf(
        listOf(
            registeredApp("com.example.client", registeredAt = 1L, lastUsedAt = UNKNOWN_DATE),
            registeredApp("com.example.client", registeredAt = 2L, lastUsedAt = 20L),
            registeredApp("com.example.other", registeredAt = UNKNOWN_DATE, lastUsedAt = 30L),
        ),
    )

    override fun revoke(packageName: String): IO<Unit> = ioEffect { revoked += packageName }

    private fun registeredApp(
        packageName: String,
        registeredAt: Long,
        lastUsedAt: Long,
    ) = AndroidIpcRegisteredApp(
        packageName = packageName,
        appLabel = "$packageName label",
        certificateDigests = listOf("digest"),
        registeredAtEpochMilliseconds = registeredAt,
        lastUsedAtEpochMilliseconds = lastUsedAt,
        installed = true,
        signerMismatch = false,
    )
}

private object TestDateFormatter : DateFormatter by FixedDateFormatter {
    override fun formatDateTime(instant: Instant): String {
        val milliseconds = instant.toEpochMilliseconds()
        require(milliseconds != UNKNOWN_DATE)
        return "at $milliseconds"
    }
}

private suspend fun RememberStateFlowScope.producedApps(
    registrations: AndroidIpcRegistrationService,
): List<ConnectedCryptoAppsState.App> {
    val state = connectedCryptoAppsStateProducer(
        registrations = registrations,
        dateFormatter = TestDateFormatter,
        confirmationRouteFactory = ConfirmationRouteFactoryDefault,
    ).first()
    return assertNotNull(state.getOrNull()).apps
}

private fun connectedCryptoApp(packageName: String) =
    ConnectedCryptoAppsState.App(
        key = packageName,
        packageName = packageName,
        label = packageName,
        signer = "signer",
        registeredAt = "registered",
        lastUsedAt = "last used",
        installed = true,
        signerMismatch = false,
        onRevoke = {},
    )

private fun connectedCryptoAppKeysForTest(
    packageNames: List<String>,
): List<String> {
    val keyBuilder = UniqueKeyBuilder()
    return packageNames.map(keyBuilder::build)
}
